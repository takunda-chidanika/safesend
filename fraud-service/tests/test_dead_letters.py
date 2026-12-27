"""Bad events are set aside, and outages never are. With a real Kafka and PostgreSQL."""
import asyncio
import json
import logging
import random
import time
from collections import Counter
from collections.abc import AsyncIterator, Awaitable, Callable
from contextlib import asynccontextmanager
from dataclasses import replace
from datetime import datetime
from hashlib import md5
from typing import Any
from uuid import UUID, uuid4

import asyncpg
import pytest
from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, ConsumerRecord, TopicPartition
from aiokafka.admin import NewTopic, RecordsToDelete

from app.domain.errors import EventRefused
from app.enums.mode import Mode
from app.enums.refusal_reason import RefusalReason
from app.main import running
from app.messaging import transfer_consumer
from app.service.impl.score_transfer_service_impl import ScoreTransferServiceImpl
from tests.door import Door
from tests.events import encode, requested
from tests.world import World, eventually

ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
BROKEN = b'{"secret-marker": '
TRIED_AGAIN = "will be tried again"
# More failures than the four tries of a bad event.
LONG_OUTAGE = 7


@pytest.fixture(autouse=True)
def log(caplog: pytest.LogCaptureFixture) -> pytest.LogCaptureFixture:
    caplog.set_level(logging.INFO)
    return caplog


@pytest.fixture
def short_waits(monkeypatch: pytest.MonkeyPatch) -> None:
    """The same number of tries, but without the long waits between them, in the service and in Kafka."""
    monkeypatch.setattr(transfer_consumer, "retry_delay", lambda _: 0.05)
    create, get = AIOKafkaConsumer.__init__, AIOKafkaConsumer.getmany

    def quick(self: AIOKafkaConsumer, *topics: str, **options: Any) -> None:
        create(self, *topics, **options, fetch_max_wait_ms=50)

    async def get_quickly(self: AIOKafkaConsumer, *partitions: TopicPartition, **options: Any) -> Any:
        return await get(self, *partitions, **{**options, "timeout_ms": 50})

    monkeypatch.setattr(AIOKafkaConsumer, "__init__", quick)
    monkeypatch.setattr(AIOKafkaConsumer, "getmany", get_quickly)


async def was_logged(log: pytest.LogCaptureFixture, text: str, times: int = 1) -> None:
    async def often_enough() -> bool:
        return log.text.count(text) >= times

    await eventually(often_enough, seconds=40)


async def never_returns(*_: object, **__: object) -> None:
    await asyncio.Event().wait()


def position(world: World, partition: int = 0, offset: int = 0) -> str:
    return f"{world.settings.requested_topic}/{partition}/{offset}"


async def assert_not_passed_over(world: World) -> None:
    """The bad event is still the next one of partition 0."""
    assert await world.committed() is None
    assert await world.decisions() == 0


async def assert_set_aside_once(world: World, value: bytes = BROKEN, copies: int = 1) -> None:
    assert [row["event_position"] for row in await world.refusals()] == [position(world)]
    assert [record.value for record in await world.copies()] == [value] * copies


# --- What is set aside


async def test_a_bad_event_is_set_aside_after_7_seconds_and_the_next_payment_continues(
    world: World, log: pytest.LogCaptureFixture
):
    """The only test here with the real waits of 1, 2 and 4 seconds."""
    behind, elsewhere = requested(), requested()
    # All of them are waiting before the start, so Kafka delivers them together.
    await world.send(BROKEN, partition=0)
    await world.send(behind, partition=0)
    await world.send(elsewhere, partition=1)

    async with running(replace(world.settings, fraud_mode=Mode.SHADOW)) as consumer:
        await world.wait_for(elsewhere)
        await was_logged(log, TRIED_AGAIN)
        first_failure = time.monotonic()
        assert await world.published_for(behind) == []
        await was_logged(log, TRIED_AGAIN, times=3)
        assert consumer.is_healthy()
        assert await world.refusals() == []
        await world.wait_for(behind)
        assert 6.5 < time.monotonic() - first_failure < 10
        await world.wait_until_committed(2)

    for attempt, seconds in enumerate((1, 2, 4), start=1):
        assert f"partition 0 offset 0 {TRIED_AGAIN} in {seconds} s, attempt {attempt} failed" in log.text
    assert log.text.count(TRIED_AGAIN) == 3
    await assert_set_aside_once(world)
    assert log.text.count("was set aside") == 1
    assert f"{position(world)} was set aside: UNREADABLE_EVENT" in log.text
    assert "secret-marker" not in log.text


# The key, the value, and whether the correlation ID can be read.
UNREADABLE: dict[str, tuple[bytes | None, bytes | None, bool]] = {
    "no value": (b"key", None, False),
    "neither key nor value": (None, None, False),
    "empty": (b"", b"", False),
    "not JSON, without a key": (None, BROKEN, False),
    "not UTF-8": (b"\xff\x00key", b"\xfe\xff\x00secret-marker", False),
    "nested too deeply": (b"key", b"[" * 100_000, False),
    "a number that is too long": (b"key", b"9" * 5000, False),
    "other spaces": (b"key", b' {"version" :  1,\r\n "secret-marker":1}\n', False),
    "very large": (b"key", random.Random(1).randbytes(1_048_000), False),
    # Kafka just accepts this one. With the headers, the copy is over 1 MB, and needs the larger limit of its topic.
    "as large as possible": (b"key", random.Random(2).randbytes(1_048_500), False),
    "wrong version": (b"key", encode(requested(version=2)), True),
    "wrong type": (b"key", encode(requested(type="transfer.scored")), True),
    "another currency": (b"key", encode(requested(currency="ZAR")), True),
    "a number as amount": (b"key", encode(requested(amount=1234.56)), True),
    "the same sender and recipient": (
        b"key", encode(requested(senderAccountId=ACCOUNT, recipientAccountId=ACCOUNT)), True),
    "a correlation ID in capitals": (b"key", encode(requested(correlationId=ACCOUNT.upper())), False),
}


async def test_every_kind_of_bad_event_is_set_aside_once_and_unchanged(
    world: World, log: pytest.LogCaptureFixture, short_waits: None
):
    expected = {}
    for number, (key, value, has_correlation_id) in enumerate(UNREADABLE.values()):
        partition = number % 3
        place = position(world, partition, await world.send(value, partition, key))
        correlation_id = json.loads(value)["correlationId"] if has_correlation_id else None
        expected[place] = (key, value, "UNREADABLE_EVENT", correlation_id)
    # A payment that comes back with another amount.
    paid = requested(amount="1234.56")
    await world.send(paid, partition=0)
    changed = json.loads(json.dumps(paid))
    changed["data"]["amount"] = "3000.01"
    place = position(world, 0, await world.send(changed, partition=0))
    expected[place] = (b"key", encode(changed), "DETAILS_DO_NOT_MATCH", paid["correlationId"])
    last = [requested() for _ in range(3)]
    ends = [await world.send(event, partition) + 1 for partition, event in enumerate(last)]

    async with running(world.settings):
        for event in last:
            await world.wait_for(event)
        for partition, end in enumerate(ends):
            await world.wait_until_committed(end, partition)

    copies = {}
    for record in await world.copies():
        headers = dict(record.headers)
        assert len(record.headers) == 5
        assert set(headers) == {"safesend-original-topic", "safesend-original-partition", "safesend-original-offset",
                                "safesend-reason", "safesend-set-aside-at"}
        topic, partition, offset = (
            headers[f"safesend-original-{name}"].decode() for name in ("topic", "partition", "offset"))
        time_text = headers["safesend-set-aside-at"].decode()
        assert datetime.strptime(time_text, "%Y-%m-%dT%H:%M:%S.%fZ") and len(time_text) == 24
        copies[f"{topic}/{partition}/{offset}"] = (record.key, record.value, headers["safesend-reason"].decode())
    assert len(await world.copies()) == len(expected)
    assert copies == {place: (key, value, reason) for place, (key, value, reason, _) in expected.items()}

    entries = {row["event_position"]: row for row in await world.refusals()}
    assert len(await world.refusals()) == len(expected)
    for place, (_, _, reason, correlation_id) in expected.items():
        entry = entries[place]
        entry_id = UUID(bytes=md5(place.encode()).digest(), version=3)
        assert (entry["actor"], entry["action"], entry["entity_type"], entry["entity_id"], entry["reason_code"],
                str(entry["correlation_id"])) == (
            "fraud-service", "READ_EVENT", "EVENT", entry_id, reason, correlation_id or str(entry_id))
        topic, partition, offset = place.split("/")
        assert log.text.count(f"{topic} partition {partition} offset {offset} {TRIED_AGAIN}") == 3, "four tries"
        assert log.text.count(f"{place} was set aside: {reason}") == 1

    # The refused repeat changed nothing about the payment. infra/demo/smoke.sh counts by correlation ID too.
    assert await world.audit(paid) == ["APPROVE"]
    assert await world.database.fetchval(
        "SELECT count(*) FROM audit_log WHERE outcome = 'APPROVE' AND correlation_id = $1::text::uuid",
        paid["correlationId"]) == 1
    assert len(await world.published_for(paid)) == 1
    assert await world.decisions() == 1 + len(last)
    assert "secret-marker" not in log.text
    for event in (paid, changed):
        for secret in (event["eventId"], event["correlationId"], *event["data"].values()):
            assert secret not in log.text or secret == "USD"


async def test_a_bad_event_that_succeeds_on_the_fourth_try_is_a_normal_payment(
    world: World, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    event = requested()
    fail_with(monkeypatch, *[refused()] * 3)
    async with running(world.settings):
        await world.send(event)
        await world.wait_for(event)
        await world.wait_until_committed(1)

    assert await world.audit(event) == ["APPROVE"]
    assert await world.refusals() == await world.copies() == []


async def test_an_event_that_is_run_again_after_the_repair_is_decided_once(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    event = requested()
    with monkeypatch.context() as faulty_version:
        faulty_version.setattr(transfer_consumer, "read_requested_event", refuse_everything)
        async with running(world.settings):
            await world.send(event)
            await world.wait_until_committed(1)
    [copy] = await world.copies()
    assert await world.decisions() == 0

    async with running(world.settings):
        for _ in range(2):
            await world.send(copy.value, key=copy.key)
        texts = await world.wait_for(event, 2)
        await world.wait_until_committed(3)
    assert len(set(texts)) == 1
    assert await world.decisions() == 1
    assert await world.audit(event) == ["APPROVE", "REPUBLISHED"]
    assert len(await world.copies()) == 1


# --- Outages are never set aside


def refused() -> EventRefused:
    return EventRefused(RefusalReason.UNREADABLE_EVENT, "Refused by the test")


def refuse_everything(_: bytes | None) -> None:
    raise refused()


def fail_with(monkeypatch: pytest.MonkeyPatch, *errors: Exception) -> None:
    """The next attempts fail with these errors, in this order. Later ones work."""
    score, waiting = ScoreTransferServiceImpl.score, list(errors)

    async def fails(self: ScoreTransferServiceImpl, request: Any) -> None:
        if waiting:
            raise waiting.pop(0)
        await score(self, request)

    monkeypatch.setattr(ScoreTransferServiceImpl, "score", fails)


# Each outage() runs inside "async with": the outage lasts as long as the block.
type Outage = Callable[[World, pytest.MonkeyPatch, Door, Door], Any]


@asynccontextmanager
async def the_database_refuses_a_row(world: World, *_: object) -> AsyncIterator[None]:
    await world.database.execute("ALTER TABLE transfer_history ADD CONSTRAINT nothing CHECK (amount < 0) NOT VALID")
    yield
    await world.database.execute("ALTER TABLE transfer_history DROP CONSTRAINT nothing")


@asynccontextmanager
async def the_database_is_down(_: World, __: object, ___: Door, postgres_door: Door) -> AsyncIterator[None]:
    await postgres_door.close()
    yield
    await postgres_door.open()


@asynccontextmanager
async def kafka_takes_no_events(_: World, monkeypatch: pytest.MonkeyPatch, kafka_door: Door, __: Door
                                ) -> AsyncIterator[None]:
    monkeypatch.setattr("app.messaging.confirmed_producer.PUBLISH_SECONDS", 0.5)
    kafka_door.freeze()
    yield
    monkeypatch.setattr("app.messaging.confirmed_producer.PUBLISH_SECONDS", 15)
    kafka_door.unfreeze()


def every_attempt(score: Callable[..., Awaitable[None]]) -> Outage:
    @asynccontextmanager
    async def outage(_: World, monkeypatch: pytest.MonkeyPatch, *__: object) -> AsyncIterator[None]:
        with monkeypatch.context() as patch:
            patch.setattr(transfer_consumer, "HANDLE_SECONDS", 0.2)
            patch.setattr(ScoreTransferServiceImpl, "score", score)
            yield

    return outage


def fails_with(error: Exception) -> Outage:
    async def score(*_: object) -> None:
        raise error

    return every_attempt(score)


OUTAGES: dict[str, Outage] = {
    "the database is down": the_database_is_down,
    "the database refuses a row": the_database_refuses_a_row,
    "Kafka takes no events": kafka_takes_no_events,
    "the time is up": every_attempt(never_returns),
    "an unknown error": fails_with(RuntimeError("secret-marker")),
    "a wrong value": fails_with(ValueError("secret-marker")),
    "a value that the database library refuses": fails_with(asyncpg.DataError("secret-marker")),
    "too much recursion outside the reader": fails_with(RecursionError("secret-marker")),
}


@pytest.mark.parametrize("outage", OUTAGES.values(), ids=OUTAGES.keys())
async def test_an_outage_is_never_set_aside_however_long_it_lasts(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch,
    kafka_door: Door, postgres_door: Door, outage: Outage,
):
    await kafka_door.open()
    await postgres_door.open()
    producers_use(monkeypatch, kafka_door)
    first, second = requested(), requested()
    async with running(replace(world.settings, db_port=postgres_door.port)):
        await world.send(first)
        await world.wait_until_committed(1)
        async with outage(world, monkeypatch, kafka_door, postgres_door):
            await world.send(second)
            await was_logged(log, TRIED_AGAIN, times=LONG_OUTAGE)
            assert await world.committed() == 1
        await world.wait_for(second)
        await world.wait_until_committed(2)

    assert await world.refusals() == await world.copies() == []
    assert (await world.audit(second))[0] == "APPROVE"
    assert await world.decisions() == 2
    assert "secret-marker" not in log.text


def producers_use(monkeypatch: pytest.MonkeyPatch, kafka_door: Door) -> None:
    """Only what the service sends goes through the door. It still reads directly from Kafka."""
    create = AIOKafkaProducer.__init__

    def through_the_door(self: AIOKafkaProducer, **options: Any) -> None:
        create(self, **{**options, "bootstrap_servers": f"127.0.0.1:{kafka_door.port}"})

    monkeypatch.setattr(AIOKafkaProducer, "__init__", through_the_door)


async def test_an_outage_between_the_four_tries_does_not_count_as_a_try(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    outage = [RuntimeError()] * 5
    fail_with(monkeypatch, refused(), *outage, refused(), refused(), *outage)
    event = requested()
    async with running(world.settings):
        await world.send(event)
        await world.wait_for(event)
        await world.wait_until_committed(1)

    # 13 failures, but only 3 of them were about the event. So the next try still had to come.
    assert log.text.count(TRIED_AGAIN) == 13
    assert await world.refusals() == await world.copies() == []


# --- Nothing is passed over without both the audit entry and the copy


async def test_without_an_audit_entry_nothing_is_copied_or_passed_over(
    world: World, log: pytest.LogCaptureFixture, short_waits: None
):
    behind = requested()
    async with running(world.settings) as consumer:
        await eventually(lambda: asyncio.sleep(0, consumer.is_healthy()))
        await world.database.execute("ALTER TABLE audit_log ADD CONSTRAINT nothing CHECK (outcome <> 'REFUSED')")
        await world.send(BROKEN)
        await world.send(behind)
        await was_logged(log, "CheckViolationError", times=4)
        assert await world.copies() == []
        await assert_not_passed_over(world)
        assert "was set aside" not in log.text
        await world.database.execute("ALTER TABLE audit_log DROP CONSTRAINT nothing")
        await world.wait_for(behind)

    await assert_set_aside_once(world)


async def test_a_bad_event_waits_while_the_database_is_down(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, postgres_door: Door
):
    await postgres_door.open()
    behind = requested()
    async with running(replace(world.settings, db_port=postgres_door.port)) as consumer:
        await eventually(lambda: asyncio.sleep(0, consumer.is_healthy()))
        await postgres_door.close()
        await world.send(BROKEN)
        await world.send(behind)
        await was_logged(log, TRIED_AGAIN, times=LONG_OUTAGE)
        assert await world.copies() == []
        await assert_not_passed_over(world)
        await postgres_door.open()
        await world.wait_for(behind)

    await assert_set_aside_once(world)


async def test_a_copy_that_kafka_does_not_confirm_holds_the_event(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch, kafka_door: Door
):
    await kafka_door.open()
    producers_use(monkeypatch, kafka_door)
    first, behind = requested(), requested()
    async with running(world.settings):
        # The service is connected to Kafka before the outage begins.
        await world.send(first, partition=1)
        await world.wait_until_committed(1, partition=1)
        async with kafka_takes_no_events(world, monkeypatch, kafka_door, kafka_door):
            await world.send(BROKEN)
            await world.send(behind)
            await was_logged(log, "TimeoutError", times=3)
            assert await world.committed() is None
            assert await world.published_for(behind) == []
            assert len(await world.refusals()) == 1
            assert "was set aside" not in log.text
        await world.wait_for(behind)

    # An older try may still arrive after the outage, so there can be more than one copy, but never more entries.
    await assert_set_aside_once(world, copies=max(1, len(await world.copies())))


async def test_a_missing_topic_holds_the_event_until_the_topic_exists(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr("app.messaging.confirmed_producer.PUBLISH_SECONDS", 1)
    missing = f"missing-{uuid4().hex}"
    behind = requested()
    async with running(replace(world.settings, dead_letter_topic=missing)):
        await world.send(BROKEN)
        await world.send(behind)
        await was_logged(log, "TimeoutError", times=2)
        await assert_not_passed_over(world)
        await world.admin.create_topics([NewTopic(missing, 1, 1)])
        await world.wait_for(behind)

    [(_, end)] = (await world.output.end_offsets([TopicPartition(missing, 0)])).items()
    assert end == 1
    assert len(await world.refusals()) == 1


# --- Stopping halfway, and two services


async def test_a_stop_at_any_step_leaves_one_audit_entry(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr("app.main.STOP_SECONDS", 0.5)
    await world.send(BROKEN)

    # Stopped during the tries. The next service begins with the first one again.
    with monkeypatch.context() as patch:
        patch.setattr(transfer_consumer, "retry_delay", lambda attempt: 60 if attempt == 3 else 0.05)
        async with running(world.settings):
            await was_logged(log, "attempt 3 failed")
    assert await world.refusals() == []
    log.clear()

    # Stopped after the audit entry, before the copy.
    with monkeypatch.context() as patch:
        patch.setattr("app.messaging.kafka_dead_letter_publisher.KafkaDeadLetterPublisher.publish", never_returns)
        async with running(world.settings):
            await eventually(world.refusals)
    assert log.text.count(TRIED_AGAIN) == 3, "a restart must not set an event aside too early"
    assert await world.copies() == []
    assert await world.committed() is None

    # Stopped after the copy, before the offset.
    with monkeypatch.context() as patch:
        patch.setattr(AIOKafkaConsumer, "commit", never_returns)
        async with running(world.settings):
            await eventually(world.copies)
    assert await world.committed() is None

    async with running(world.settings):
        await world.wait_until_committed(1)
    await assert_set_aside_once(world, copies=2)


async def test_two_services_leave_one_audit_entry_for_each_event(world: World, short_waits: None):
    for partition in range(3):
        for _ in range(2):
            await world.send(BROKEN, partition)

    async with running(world.settings):
        await eventually(world.refusals)
        # Partitions change hands twice: when the second service arrives, and when it leaves.
        async with running(world.settings):
            await asyncio.sleep(1.5)
        for partition in range(3):
            await world.wait_until_committed(2, partition)

    everything = {position(world, partition, offset) for partition in range(3) for offset in range(2)}
    entries = Counter(row["event_position"] for row in await world.refusals())
    assert entries == Counter(everything)
    assert {_original(record) for record in await world.copies()} == everything


def _original(record: ConsumerRecord) -> str:
    headers = dict(record.headers)
    return "/".join(headers[f"safesend-original-{name}"].decode() for name in ("topic", "partition", "offset"))


async def test_a_rebalance_starts_the_count_again(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(transfer_consumer, "retry_delay", lambda attempt: 60 if attempt == 3 else 0.05)
    async with running(world.settings) as consumer:
        await world.send(BROKEN)
        await was_logged(log, "attempt 3 failed")
        monkeypatch.setattr(transfer_consumer, "retry_delay", lambda _: 0.05)
        consumer.on_partitions_revoked([])
        await world.wait_until_committed(1)

    assert log.text.count("attempt 1 failed") == 2
    assert log.text.count(TRIED_AGAIN) == 6
    await assert_set_aside_once(world)


async def test_the_next_event_does_not_inherit_the_tries_of_one_that_kafka_deleted(
    world: World, log: pytest.LogCaptureFixture, short_waits: None, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(transfer_consumer, "retry_delay", lambda attempt: 1.5 if attempt == 3 else 0.05)
    partition = TopicPartition(world.settings.requested_topic, 0)
    async with running(world.settings):
        await world.send(BROKEN)
        await world.send(BROKEN)
        await was_logged(log, "offset 0 will be tried again", times=3)
        # As after the 7 days for which Kafka keeps an event.
        await world.admin.delete_records({partition: RecordsToDelete(1)})
        await world.wait_until_committed(2)

    assert log.text.count("offset 1 will be tried again") == 3
    assert [row["event_position"] for row in await world.refusals()] == [position(world, offset=1)]
