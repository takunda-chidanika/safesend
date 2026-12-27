import asyncio
import logging
import time
import traceback
from collections.abc import Awaitable, Callable, Collection
from dataclasses import dataclass, replace

from aiokafka import AIOKafkaConsumer, ConsumerRebalanceListener, ConsumerRecord, TopicPartition
from aiokafka.errors import KafkaError

from app.domain.errors import EventRefused
from app.domain.refused_event import RefusedEvent
from app.messaging.client_stopper import stop_client
from app.messaging.requested_event import read_correlation_id, read_requested_event
from app.service.score_transfer_service import ScoreTransferService
from app.service.set_aside_event_service import SetAsideEventService

# A bad event is tried again three times before it is set aside.
TRIES = 4
START_SECONDS = 60
# For one try, which includes setting the event aside.
HANDLE_SECONDS = 30
COMMIT_SECONDS = 10
KAFKA_CHECK_SECONDS = 10
# Longer than the slowest turn of the loop, which is handling, a commit and a check of Kafka.
STUCK_SECONDS = 60

log = logging.getLogger(__name__)


def retry_delay(attempt: int) -> int:
    """1, 2, 4, 8 and 16 seconds, then always 30."""
    return min(2 ** (min(attempt, 6) - 1), 30)


@dataclass(frozen=True)
class _Hold:
    """A partition that waits because its next event could not be processed.

    The two counts are separate, so that an outage never uses up the tries of a bad event.
    """

    offset: int
    refusals: int = 0
    outages: int = 0
    resume_at: float = 0


class TransferConsumer(ConsumerRebalanceListener):
    """Reads transfer.requested, one event at a time, and never skips one.

    Only an event that is wrong itself is set aside, after four tries. After an outage it tries again without end.
    """

    def __init__(
        self, bootstrap_servers: str, topic: str, group: str, scoring: ScoreTransferService,
        setting_aside: SetAsideEventService, prepare: Callable[[], Awaitable[None]],
    ) -> None:
        self._bootstrap_servers = bootstrap_servers
        self._topic = topic
        self._group = group
        self._scoring = scoring
        self._setting_aside = setting_aside
        self._prepare = prepare
        self._holds: dict[TopicPartition, _Hold] = {}
        self._stopping = asyncio.Event()
        self._reading = False
        self._last_turn = 0.0
        self._last_check = 0.0

    def is_healthy(self) -> bool:
        """True only while events are really being read. A loop that hangs stops being healthy too."""
        return self._reading and time.monotonic() - self._last_turn < STUCK_SECONDS

    def stop(self) -> None:
        """Lets run() finish the event it is working on and return."""
        self._stopping.set()

    async def run(self) -> None:
        """Connects and reads until stop(). After any failure it starts again with new connections."""
        attempt = 0
        while not self._stopping.is_set():
            consumer = AIOKafkaConsumer(
                bootstrap_servers=self._bootstrap_servers, group_id=self._group, enable_auto_commit=False,
                auto_offset_reset="earliest")
            consumer.subscribe([self._topic], listener=self)
            try:
                async with asyncio.timeout(START_SECONDS):
                    await self._prepare()
                    await consumer.start()
                attempt = 0
                await self._read(consumer)
            except Exception as error:
                attempt += 1
                log.error("The consumer stopped: %s. It starts again in %s s", _describe(error), retry_delay(attempt))
            finally:
                self._reading = False
                await stop_client(consumer)
            await self._wait_before_restart(attempt)

    async def _wait_before_restart(self, attempt: int) -> None:
        # Waits on the event instead of sleeping, so that stop() does not have to wait too.
        try:
            async with asyncio.timeout(retry_delay(attempt)):
                await self._stopping.wait()
        except TimeoutError:
            pass  # The delay is over and nobody asked to stop.

    async def _read(self, consumer: AIOKafkaConsumer) -> None:
        log.info("Reading %s", self._topic)
        self._last_check = time.monotonic()
        while not self._stopping.is_set():
            self._last_turn = time.monotonic()
            self._reading = True
            self._resume_due_partitions(consumer)
            await self._check_kafka(consumer)
            # The timeout is for a rebalance that never ends. getmany() ignores its own timeout then.
            async with asyncio.timeout(STUCK_SECONDS):
                # One record at a time, so nothing behind a failed event is already in our hands.
                batches = await consumer.getmany(timeout_ms=500, max_records=1)
            for partition, records in batches.items():
                for record in records:
                    await self._handle(consumer, partition, record)

    async def _check_kafka(self, consumer: AIOKafkaConsumer) -> None:
        """An aiokafka consumer hides an outage and looks idle. Asking for the topics fails instead."""
        if time.monotonic() - self._last_check >= KAFKA_CHECK_SECONDS:
            async with asyncio.timeout(COMMIT_SECONDS):
                await consumer.topics()
            self._last_check = time.monotonic()

    async def _handle(self, consumer: AIOKafkaConsumer, partition: TopicPartition, record: ConsumerRecord) -> None:
        try:
            async with asyncio.timeout(HANDLE_SECONDS):
                await self._score_or_set_aside(partition, record)
        except Exception as error:
            self._hold(consumer, partition, record.offset, error)
            return
        self._holds.pop(partition, None)
        await self._commit(consumer, partition, record.offset)

    async def _score_or_set_aside(self, partition: TopicPartition, record: ConsumerRecord) -> None:
        """When this returns, the event is done. Any error means that it is tried again."""
        try:
            await self._scoring.score(read_requested_event(record.value))
        except EventRefused as refused:
            if self._last_hold(partition, record.offset).refusals + 1 < TRIES:
                raise
            event = RefusedEvent(partition.topic, partition.partition, record.offset, record.key, record.value,
                                 refused.reason, read_correlation_id(record.value))
            # If this fails, its error counts as an outage. The next try then comes straight back to this line.
            await self._setting_aside.set_aside(event)
            log.error("%s was set aside: %s", event.position, event.reason)

    async def _commit(self, consumer: AIOKafkaConsumer, partition: TopicPartition, offset: int) -> None:
        try:
            async with asyncio.timeout(COMMIT_SECONDS):
                await consumer.commit({partition: offset + 1})
        except (KafkaError, TimeoutError) as error:
            # The event is done. At worst it arrives again, here or in another service, and is only republished.
            log.warning("%s partition %s offset %s was not committed: %s",
                        partition.topic, partition.partition, offset, _describe(error))

    def _hold(self, consumer: AIOKafkaConsumer, partition: TopicPartition, offset: int, error: Exception) -> None:
        """Pauses this partition only, so that the other customers do not wait."""
        hold = self._last_hold(partition, offset)
        if isinstance(error, EventRefused):
            attempts = hold.refusals + 1
            hold = replace(hold, refusals=attempts)
        else:
            attempts = hold.outages + 1
            hold = replace(hold, outages=attempts)
        delay = retry_delay(attempts)
        log.error("%s partition %s offset %s will be tried again in %s s, attempt %s failed: %s",
                  partition.topic, partition.partition, offset, delay, attempts, _describe(error))
        if partition not in consumer.assignment():
            return  # A rebalance gave it to another service, which reads the event again.
        consumer.pause(partition)
        # Back to the failed event. This also drops the later ones that aiokafka has already fetched.
        consumer.seek(partition, offset)
        self._holds[partition] = replace(hold, resume_at=time.monotonic() + delay)

    def _last_hold(self, partition: TopicPartition, offset: int) -> _Hold:
        """What is known about earlier tries of this event. The counts of another event never apply to it."""
        hold = self._holds.get(partition)
        return hold if hold is not None and hold.offset == offset else _Hold(offset)

    def _resume_due_partitions(self, consumer: AIOKafkaConsumer) -> None:
        # Asks the consumer what is paused. A pause without a hold would otherwise last forever.
        for partition in consumer.paused():
            hold = self._holds.get(partition)
            if hold is None or time.monotonic() >= hold.resume_at:
                consumer.resume(partition)

    # aiokafka calls these two around a rebalance. It forgets every pause then, so the holds must go too. The failed
    # event was never committed, so whoever gets the partition reads it again.

    def on_partitions_revoked(self, revoked: Collection[TopicPartition]) -> None:
        self._holds.clear()

    def on_partitions_assigned(self, assigned: Collection[TopicPartition]) -> None:
        self._holds.clear()


def _describe(error: Exception) -> str:
    """Never the message of a library's error, because those can repeat the event."""
    if isinstance(error, EventRefused):
        return str(error)
    place = traceback.extract_tb(error.__traceback__)[-1]
    return f"{type(error).__name__} in {place.name}, line {place.lineno}"
