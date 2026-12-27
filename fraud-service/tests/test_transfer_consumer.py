"""The whole service with a real Kafka and PostgreSQL, but without the web server."""
import asyncio
import json
import logging
from collections.abc import Awaitable, Callable
from dataclasses import replace
from typing import Any
from uuid import uuid4

import pytest
from aiokafka import AIOKafkaConsumer, AIOKafkaProducer
from aiokafka.errors import CommitFailedError

from app.enums.mode import Mode
from app.main import running
from app.messaging.scored_event_publisher import ScoredEventPublisher
from app.messaging.transfer_consumer import TransferConsumer, retry_delay
from app.service.impl.score_transfer_service_impl import ScoreTransferServiceImpl
from tests.door import Door
from tests.events import assert_matches_contract, requested
from tests.world import World, eventually


@pytest.fixture(autouse=True)
def log(caplog: pytest.LogCaptureFixture) -> pytest.LogCaptureFixture:
    caplog.set_level(logging.INFO)
    return caplog


async def was_held(log: pytest.LogCaptureFixture, times: int = 1) -> None:
    async def logged() -> bool:
        return log.text.count("will be tried again") >= times

    await eventually(logged)


def assert_no_content(log: pytest.LogCaptureFixture, event: dict[str, Any]) -> None:
    data = event["data"]
    for value in (event["eventId"], event["correlationId"], data["transferId"], data["senderAccountId"],
                  data["recipientAccountId"], str(data["amount"])):
        assert value not in log.text


# --- Deciding and publishing


@pytest.mark.parametrize(
    ("amount", "decision", "reasons"),
    [("4999.99", "APPROVE", []), ("5000.00", "REVIEW", ["AMOUNT_AT_OR_OVER_LIMIT"])],
)
async def test_publishes_the_decision_of_the_old_rule(
    world: World, log: pytest.LogCaptureFixture, amount: str, decision: str, reasons: list[str]
):
    event = requested(amount=amount, channel="WEB")
    async with running(world.settings):
        await world.send(event)
        [text] = await world.wait_for(event)
        await world.wait_until_committed(1)

    scored = json.loads(text)
    assert_matches_contract(scored)
    assert scored["eventId"] != event["eventId"]
    assert scored["correlationId"] == event["correlationId"]
    copied = ("transferId", "senderAccountId", "recipientAccountId", "amount", "currency")
    assert scored["data"] == {name: event["data"][name] for name in copied} | {
        "score": None, "decision": decision, "decidedBy": "OLD", "reasons": reasons}
    [record] = await world.published()
    assert record.key.decode() == event["data"]["senderAccountId"]
    assert await world.audit(event) == [decision]
    assert_no_content(log, event)


async def test_a_repeat_publishes_the_same_event_again(world: World):
    event = requested()
    async with running(world.settings):
        await world.send(event)
        await world.send(event)
        texts = await world.wait_for(event, 2)
        await world.wait_until_committed(2)

    assert texts[0] == texts[1]
    assert await world.decisions() == 1
    assert await world.audit(event) == ["APPROVE", "REPUBLISHED"]


async def test_two_services_share_the_work_and_decide_once(world: World):
    # The same events on two partitions, so that both services work on the same transfers.
    events = [requested() for _ in range(20)]
    async with running(world.settings), running(world.settings):
        await asyncio.gather(*(world.send(event, partition) for event in events for partition in (0, 1)))
        for event in events:
            texts = await world.wait_for(event, 2)
            assert len(set(texts)) == 1

    assert await world.decisions() == 20


# --- The modes


async def test_live_publishes_the_decision_of_the_new_rules(world: World, log: pytest.LogCaptureFixture):
    # A new sender pays 3000.01 six times within 10 minutes: 15 + 30 points, and 30 more for the sixth.
    first = requested(amount="3000.01")
    same = {name: first["data"][name] for name in ("senderAccountId", "recipientAccountId")}
    events = [first, *(requested(amount="3000.01", **same) for _ in range(5))]
    async with running(replace(world.settings, fraud_mode=Mode.LIVE)):
        for event in events:
            await world.send(event)
        texts = [(await world.wait_for(event))[0] for event in events]
        await world.wait_until_committed(6)

    for text in texts:
        assert_matches_contract(json.loads(text))
    data = [json.loads(text)["data"] for text in texts]
    assert [(d["score"], d["decision"], d["decidedBy"]) for d in data] == [(45, "REVIEW", "NEW")] * 5 + [
        (75, "BLOCK", "NEW")]
    assert data[-1]["reasons"] == ["NEW_RECIPIENT", "HIGH_VELOCITY", "NEW_ACCOUNT_LARGE"]
    assert await world.audit(events[-1]) == ["BLOCK"]
    assert_no_content(log, events[-1])


async def test_each_payment_is_decided_once_while_the_mode_changes(world: World):
    modes = [Mode.LEGACY, Mode.SHADOW, Mode.LIVE, Mode.LEGACY]
    # The old rule approves 3000.01, and the new rules send it to a person.
    events = [requested(amount="3000.01") for _ in modes]
    for done, (mode, event) in enumerate(zip(modes, events, strict=True)):
        async with running(replace(world.settings, fraud_mode=mode)):
            await world.send(event)
            # The payment of the mode before comes again.
            await world.send(events[max(done - 1, 0)])
            await world.wait_until_committed(2 * (done + 1))

    results = [{(d["decision"], d["decidedBy"]) for d in (json.loads(text)["data"] for text in texts)}
               for texts in [await world.published_for(event) for event in events]]
    assert results == [{("APPROVE", "OLD")}, {("APPROVE", "OLD")}, {("REVIEW", "NEW")}, {("APPROVE", "OLD")}]
    assert await world.decisions() == 4


# --- Stopping halfway


async def test_recovers_after_stopping_between_saving_and_publishing(world: World, monkeypatch: pytest.MonkeyPatch):
    event = requested()
    with monkeypatch.context() as patch:
        patch.setattr(ScoredEventPublisher, "publish", never_returns)
        async with running(world.settings):
            await world.send(event)
            await eventually(world.decisions)
    assert await world.published() == []
    assert await world.committed() is None

    async with running(world.settings):
        await world.wait_for(event)
        await world.wait_until_committed(1)
    assert await world.decisions() == 1
    # Published for the first time, but on a later attempt.
    assert await world.audit(event) == ["APPROVE", "REPUBLISHED"]


async def test_recovers_after_stopping_between_publishing_and_the_commit(
    world: World, monkeypatch: pytest.MonkeyPatch
):
    event = requested()
    with monkeypatch.context() as patch:
        patch.setattr(AIOKafkaConsumer, "commit", never_returns)
        async with running(world.settings):
            await world.send(event)
            await world.wait_for(event)
    assert await world.committed() is None

    async with running(world.settings):
        texts = await world.wait_for(event, 2)
        await world.wait_until_committed(1)
    assert texts[0] == texts[1]
    assert await world.decisions() == 1


async def never_returns(*_: object, **__: object) -> None:
    await asyncio.Event().wait()


async def test_commits_only_after_kafka_confirmed_the_published_event(world: World, monkeypatch: pytest.MonkeyPatch):
    waiting, confirmed = asyncio.Event(), asyncio.Event()
    send = AIOKafkaProducer.send_and_wait

    async def slow_send(producer: AIOKafkaProducer, topic: str, *args: Any, **kwargs: Any) -> Any:
        result = await send(producer, topic, *args, **kwargs)
        if topic == world.settings.scored_topic:
            waiting.set()
            await confirmed.wait()
        return result

    monkeypatch.setattr(AIOKafkaProducer, "send_and_wait", slow_send)
    async with running(world.settings):
        await world.send(requested())
        await asyncio.wait_for(waiting.wait(), 20)
        await asyncio.sleep(0.5)  # Time enough for a commit that comes too early.
        assert await world.committed() is None
        confirmed.set()
        await world.wait_until_committed(1)


# --- Events that cannot be processed


BAD_EVENTS = {
    "no value": None,
    "not JSON": b'{"secret-marker": ',
    "wrong version": requested(version=2),
    "number as amount": requested(amount=1234.56),
    "same sender and recipient": requested(senderAccountId="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                                           recipientAccountId="aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"),
}


@pytest.mark.parametrize("bad", BAD_EVENTS.values(), ids=BAD_EVENTS.keys())
async def test_holds_a_bad_event_without_skipping_it(
    world: World, log: pytest.LogCaptureFixture, bad: dict[str, Any] | bytes | None
):
    behind, elsewhere = requested(), requested()
    # All of them are waiting before the start, so Kafka delivers them together.
    await world.send(bad, partition=0)
    await world.send(behind, partition=0)
    await world.send(elsewhere, partition=1)

    async with running(world.settings) as consumer:
        await world.wait_for(elsewhere)
        await was_held(log, times=2)
        assert consumer.is_healthy()

    assert await world.published_for(behind) == []
    assert await world.committed(0) is None
    assert await world.decisions() == 1
    assert f"{world.settings.requested_topic} partition 0 offset 0" in log.text
    assert "secret-marker" not in log.text
    if isinstance(bad, dict):
        assert_no_content(log, bad)


async def test_holds_a_transfer_that_comes_back_with_other_details(world: World, log: pytest.LogCaptureFixture):
    event = requested()
    changed = json.loads(json.dumps(event))
    changed["data"]["amount"] = "3000.01"
    async with running(world.settings):
        await world.send(event)
        await world.send(changed)
        await was_held(log, times=2)

    assert len(await world.published_for(event)) == 1
    assert await world.committed() == 1
    assert_no_content(log, changed)


async def test_a_database_error_shows_no_content_and_the_event_succeeds_once_it_is_repaired(
    world: World, log: pytest.LogCaptureFixture
):
    event = requested(amount="1234.56")
    async with running(world.settings) as consumer:
        await eventually(consumer_is_healthy(consumer))
        # PostgreSQL's message for this repeats the whole row.
        await world.database.execute("ALTER TABLE transfer_history ADD CONSTRAINT nothing CHECK (amount < 0)")
        await world.send(event)
        await was_held(log)
        await world.database.execute("ALTER TABLE transfer_history DROP CONSTRAINT nothing")
        await world.wait_for(event)
        await world.wait_until_committed(1)

    assert await world.audit(event) == ["APPROVE"]
    assert_no_content(log, event)


async def test_a_paused_partition_resumes_even_if_its_hold_was_forgotten(
    world: World, log: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
):
    """An older client that is still closing calls the same rebalance methods, while the new one has a pause."""
    event = requested()
    score = ScoreTransferServiceImpl.score
    with monkeypatch.context() as patch:

        async def fails(*_: object) -> None:
            raise RuntimeError

        patch.setattr(ScoreTransferServiceImpl, "score", fails)
        async with running(world.settings) as consumer:
            await world.send(event)
            await was_held(log)
            patch.setattr(ScoreTransferServiceImpl, "score", score)
            consumer.on_partitions_revoked([])
            await world.wait_for(event)


def test_waits_longer_each_time_up_to_30_seconds():
    assert [retry_delay(attempt) for attempt in (1, 2, 3, 4, 5, 6, 7, 100_000)] == [1, 2, 4, 8, 16, 30, 30, 30]


async def test_a_held_event_survives_a_rebalance(
    world: World, log: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
):
    broken = True
    score = ScoreTransferServiceImpl.score

    async def sometimes(self: ScoreTransferServiceImpl, request: Any) -> None:
        if broken:
            raise RuntimeError("secret-marker")
        await score(self, request)

    monkeypatch.setattr(ScoreTransferServiceImpl, "score", sometimes)
    events = [requested() for _ in range(3)]
    async with running(world.settings):
        for partition, event in enumerate(events):
            await world.send(event, partition)
        await was_held(log, times=3)
        async with running(world.settings):
            broken = False
            for partition, event in enumerate(events):
                await world.wait_for(event)
                await world.wait_until_committed(1, partition)
        # The second service has left. The first one takes its partitions back.
        for partition in range(3):
            await world.send(requested(), partition)
        for partition in range(3):
            await world.wait_until_committed(2, partition)

    assert await world.decisions() == 6
    assert "secret-marker" not in log.text


async def test_a_failed_commit_does_not_stop_the_consumer(
    world: World, log: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
):
    commit = AIOKafkaConsumer.commit
    failures = 1

    async def fails_once(consumer: AIOKafkaConsumer, offsets: Any) -> None:
        nonlocal failures
        if failures:
            failures -= 1
            raise CommitFailedError("rebalanced")
        await commit(consumer, offsets)

    monkeypatch.setattr(AIOKafkaConsumer, "commit", fails_once)
    async with running(world.settings):
        await world.send(requested())
        await world.send(requested())
        await world.wait_until_committed(2)

    assert len(await world.published()) == 2


# --- Outages


def consumer_is_healthy(consumer: TransferConsumer, expected: bool = True) -> Callable[[], Awaitable[bool]]:
    async def check() -> bool:
        return consumer.is_healthy() is expected

    return check


async def test_waits_for_kafka_and_the_database_at_startup(world: World, kafka_door: Door, postgres_door: Door):
    await postgres_door.open()
    await postgres_door.close()
    settings = replace(world.settings, kafka_bootstrap_servers=f"127.0.0.1:{kafka_door.port}",
                       db_port=postgres_door.port)
    event = requested()
    await world.send(event)

    async with running(settings) as consumer:
        await asyncio.sleep(0.5)
        assert not consumer.is_healthy()
        await postgres_door.open()
        await asyncio.sleep(1.5)
        assert not consumer.is_healthy()
        await kafka_door.open()
        await world.wait_for(event)
        assert consumer.is_healthy()


async def test_continues_after_a_database_outage(world: World, postgres_door: Door, log: pytest.LogCaptureFixture):
    await postgres_door.open()
    first, second = requested(), requested()
    async with running(replace(world.settings, db_port=postgres_door.port)):
        await world.send(first)
        await world.wait_for(first)
        await postgres_door.close()
        await world.send(second)
        await was_held(log)
        await postgres_door.open()
        await world.wait_for(second)
        await world.wait_until_committed(2)


async def test_is_unhealthy_during_a_kafka_outage_and_continues_after_it(
    world: World, kafka_door: Door, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr("app.messaging.transfer_consumer.KAFKA_CHECK_SECONDS", 0.5)
    await kafka_door.open()
    settings = replace(world.settings, kafka_bootstrap_servers=f"127.0.0.1:{kafka_door.port}")
    first, second = requested(), requested()
    async with running(settings) as consumer:
        await world.send(first)
        await world.wait_for(first)
        await kafka_door.close()
        await eventually(consumer_is_healthy(consumer, expected=False))
        await world.send(second)
        await kafka_door.open()
        await world.wait_for(second)
        await eventually(consumer_is_healthy(consumer))


async def test_a_kafka_that_never_answers_is_an_error_and_not_an_endless_wait(
    world: World, kafka_door: Door, log: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr("app.messaging.scored_event_publisher.PUBLISH_SECONDS", 1)
    # Only the publisher goes through the door.
    await kafka_door.open()
    create = AIOKafkaProducer.__init__

    def through_the_door(self: AIOKafkaProducer, **options: Any) -> None:
        create(self, **{**options, "bootstrap_servers": f"127.0.0.1:{kafka_door.port}"})

    monkeypatch.setattr(AIOKafkaProducer, "__init__", through_the_door)
    first, second = requested(), requested()
    async with running(world.settings):
        await world.send(first)
        await world.wait_for(first)
        await world.wait_until_committed(1)
        kafka_door.freeze()
        await world.send(second)
        await was_held(log)
        assert await world.committed() == 1
        kafka_door.unfreeze()
        texts = await world.wait_for(second)
        await world.wait_until_committed(2)

    assert len(set(texts)) == 1
    assert await world.decisions() == 2


async def test_a_crash_of_the_loop_is_unhealthy_and_the_loop_starts_again(
    world: World, log: pytest.LogCaptureFixture, monkeypatch: pytest.MonkeyPatch
):
    event = requested()
    async with running(world.settings) as consumer:
        await eventually(consumer_is_healthy(consumer))
        with monkeypatch.context() as patch:

            async def crashes(*_: object, **__: object) -> None:
                raise MemoryError("secret-marker")

            patch.setattr(AIOKafkaConsumer, "getmany", crashes)
            await eventually(consumer_is_healthy(consumer, expected=False))
        await world.send(event)
        await world.wait_for(event)
        assert consumer.is_healthy()

    assert not consumer.is_healthy(), "a stopped consumer is not healthy"
    assert "secret-marker" not in log.text
