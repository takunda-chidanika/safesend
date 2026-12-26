import asyncio

from aiokafka import AIOKafkaProducer

from app.domain.old_rule import RuleResult
from app.domain.transfer import ScoreRequest, Transfer
from app.messaging.client_stopper import stop_client
from app.messaging.scored_event import write_scored_event

PUBLISH_SECONDS = 15


class ScoredEventPublisher:
    def __init__(self, bootstrap_servers: str, topic: str) -> None:
        self._bootstrap_servers = bootstrap_servers
        self._topic = topic
        self._producer: AIOKafkaProducer | None = None

    def write(self, request: ScoreRequest, result: RuleResult) -> str:
        return write_scored_event(request, result)

    async def publish(self, transfer: Transfer, event: str) -> None:
        # The key keeps one sender's transfers in order.
        key = str(transfer.sender_account_id).encode()
        try:
            # An idempotent producer retries without end, so the time limit has to be ours.
            async with asyncio.timeout(PUBLISH_SECONDS):
                if self._producer is None:
                    self._producer = AIOKafkaProducer(
                        bootstrap_servers=self._bootstrap_servers, acks="all", enable_idempotence=True)
                    await self._producer.start()
                await self._producer.send_and_wait(self._topic, event.encode(), key)
        except Exception:
            # Some errors break a producer for good, so the next attempt gets a new one. The old one may still send
            # this event later. That is only a repeat with the same eventId, which consumers ignore.
            await self.stop()
            raise

    async def stop(self) -> None:
        producer, self._producer = self._producer, None
        if producer is not None:
            await stop_client(producer)
