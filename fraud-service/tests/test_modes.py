"""The three modes with a real PostgreSQL. The publisher writes the real event, but keeps it instead of sending it."""
import asyncio
import json
import logging
from collections.abc import Sequence
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from typing import Any
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.domain import old_rule
from app.domain.money import Money
from app.domain.new_rules import NewResult
from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.enums.decision import Decision
from app.enums.mode import Mode
from app.messaging.requested_event import read_requested_event
from app.messaging.scored_event import write_scored_event
from app.repository.migration_runner import migrate
from app.repository.postgres_decision_store import PostgresDecisionStore
from app.repository.sender_history_reader import lock_sender
from app.service.impl import score_transfer_service_impl
from app.service.impl.score_transfer_service_impl import ScoreTransferServiceImpl
from tests.events import assert_matches_contract, encode, requested

NOW = datetime(2026, 12, 27, 8, 0, tzinfo=UTC)
LONG_AGO = NOW - timedelta(days=30)
READ_HISTORY = "app.repository.sender_history_reader.READ_HISTORY"
SHADOW_SECONDS = "app.service.impl.score_transfer_service_impl.SHADOW_SECONDS"


class KeepingPublisher:
    def __init__(self) -> None:
        self.sent: list[str] = []

    def write(self, request: ScoreRequest, verdict: Verdict) -> str:
        return write_scored_event(request, verdict)

    async def publish(self, transfer: Transfer, event: str) -> None:
        self.sent.append(event)


class Bank:
    """Sends payments through the service and shows what came out."""

    def __init__(self, database: asyncpg.Pool) -> None:
        self.database = database

    async def pay(
        self, mode: Mode, sender: UUID, amount: str, to: UUID | None = None, at: datetime = NOW
    ) -> dict[str, Any]:
        transfer = Transfer(uuid4(), sender, to or uuid4(), Money(Decimal(amount)))
        return await self.score(mode, ScoreRequest(transfer, at, uuid4()))

    async def score(self, mode: Mode, request: ScoreRequest) -> dict[str, Any]:
        publisher = KeepingPublisher()
        await ScoreTransferServiceImpl(PostgresDecisionStore(self.database), publisher, mode).score(request)
        [text] = publisher.sent
        event = json.loads(text)
        assert_matches_contract(event)
        return event

    async def regular_customer(self, amount: str, friend: UUID | None = None) -> UUID:
        """20 approved payments to one friend. All are older than 24 hours, as in the brief."""
        sender, friend = uuid4(), friend or uuid4()
        for day in range(20):
            await self.pay(Mode.LEGACY, sender, amount, friend, LONG_AGO + timedelta(days=day))
        return sender

    async def row(self, event: dict[str, Any]) -> asyncpg.Record:
        return await self.database.fetchrow(
            "SELECT * FROM decisions WHERE transfer_id = $1", UUID(event["data"]["transferId"]))


@pytest.fixture
async def bank(database: asyncpg.Pool) -> Bank:
    await migrate(database)
    return Bank(database)


def outcome(event: dict[str, Any]) -> tuple[int | None, str]:
    return event["data"]["score"], event["data"]["decision"]


# --- The scenarios of the brief. Each entry is the amount and the minutes after the first payment.

SCENARIOS = {
    "normal": ("200.00", [("250.00", 0)], [(15, "APPROVE")]),
    "account takeover": ("200.00", [("3000.00", 0)], [(50, "REVIEW")]),
    "rapid drain": ("200.00", [("2000.00", minute) for minute in range(6)], [(50, "REVIEW")] * 5 + [(80, "BLOCK")]),
    "splitting": ("2000.00", [("4600.00", 60 * hour) for hour in range(3)],
                  [(15, "APPROVE"), (15, "APPROVE"), (50, "REVIEW")]),
}
scenarios = pytest.mark.parametrize(("usual", "payments", "expected"), SCENARIOS.values(), ids=SCENARIOS.keys())


async def play(bank: Bank, mode: Mode, usual: str, payments: Sequence[tuple[str, int]]) -> list[dict[str, Any]]:
    sender = await bank.regular_customer(usual)
    return [await bank.pay(mode, sender, amount, at=NOW + timedelta(minutes=minute)) for amount, minute in payments]


@scenarios
async def test_live_gives_the_scores_of_the_brief(
    bank: Bank, usual: str, payments: list[tuple[str, int]], expected: list[tuple[int, str]]
):
    events = await play(bank, Mode.LIVE, usual, payments)

    assert [outcome(event) for event in events] == expected
    assert {event["data"]["decidedBy"] for event in events} == {"NEW"}
    for event in events:
        row = await bank.row(event)
        assert (row["mode"], row["decided_by"], row["old_decision"]) == ("LIVE", "NEW", "APPROVE")
        assert (row["new_score"], row["new_decision"]) == outcome(event)
        assert row["final_decision"] == event["data"]["decision"]
        assert row["new_reasons"] == event["data"]["reasons"]
        assert not row["new_failed"]


@scenarios
@pytest.mark.parametrize("rules_fail", [False, True], ids=["rules work", "rules fail"])
async def test_shadow_publishes_exactly_what_legacy_does(
    bank: Bank, monkeypatch: pytest.MonkeyPatch, usual: str, payments: list[tuple[str, int]],
    expected: list[tuple[int, str]], rules_fail: bool
):
    if rules_fail:
        monkeypatch.setattr(score_transfer_service_impl.new_rules, "score", broken_rule)
    payments = [*payments, ("5000.00", 120)]

    legacy = await play(bank, Mode.LEGACY, usual, payments)
    shadow = await play(bank, Mode.SHADOW, usual, payments)

    decided = ("amount", "currency", "score", "decision", "decidedBy", "reasons")
    assert [{name: event["data"][name] for name in decided} for event in shadow] == [
        {name: event["data"][name] for name in decided} for event in legacy]
    assert [event["data"]["decision"] for event in shadow] == ["APPROVE"] * len(expected) + ["REVIEW"]
    for event in shadow:
        row = await bank.row(event)
        assert row["new_failed"] is rules_fail
        assert (row["new_decision"] is None) is rules_fail


def test_the_same_request_gives_the_same_event_in_legacy_and_shadow():
    request = read_requested_event(encode(requested(amount="5000.00")))
    old = old_rule.decide(request.transfer.amount)
    new = NewResult(80, Decision.BLOCK, ("NEW_RECIPIENT", "HIGH_VELOCITY", "JUST_UNDER_LIMIT"))

    legacy, shadow = (json.loads(write_scored_event(request, verdict))
                      for verdict in (Verdict(Mode.LEGACY, old), Verdict(Mode.SHADOW, old, new)))

    for event in (legacy, shadow):
        del event["eventId"], event["occurredAt"]
    assert shadow == legacy


def broken_rule(*_: object) -> None:
    raise ZeroDivisionError("secret-marker")


async def test_shadow_saves_both_results(bank: Bank):
    sender = await bank.regular_customer("200.00")

    event = await bank.pay(Mode.SHADOW, sender, "3000.00")

    assert (event["data"]["decision"], event["data"]["decidedBy"], event["data"]["score"]) == ("APPROVE", "OLD", None)
    row = await bank.row(event)
    assert (row["mode"], row["old_decision"], row["final_decision"], row["decided_by"]) == (
        "SHADOW", "APPROVE", "APPROVE", "OLD")
    assert (row["new_decision"], row["new_score"], row["new_reasons"]) == (
        "REVIEW", 50, ["NEW_RECIPIENT", "AMOUNT_UNUSUAL"])


# --- SHADOW cannot hurt


FAILURES = {
    "database error": "SELECT 1 / 0",
    "slow query": "SELECT pg_sleep(30)",
    "lost connection": "SELECT pg_terminate_backend(pg_backend_pid())",
}


@pytest.mark.parametrize("query", FAILURES.values(), ids=FAILURES.keys())
async def test_shadow_keeps_the_old_decision_when_the_history_cannot_be_read(
    bank: Bank, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture, query: str
):
    monkeypatch.setattr(READ_HISTORY, f"{query} WHERE $1::uuid <> $2::uuid AND $3::timestamptz > $4::timestamptz"
                                      " AND $5::timestamptz > $4::timestamptz AND $6::numeric < $7::numeric")
    monkeypatch.setattr(SHADOW_SECONDS, 0.5)

    async with asyncio.timeout(5):
        event = await bank.pay(Mode.SHADOW, uuid4(), "5000.00")

    await assert_only_the_old_result(bank, event, caplog)


async def test_shadow_does_not_wait_long_for_the_sender_lock(
    bank: Bank, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
):
    monkeypatch.setattr(SHADOW_SECONDS, 0.5)
    sender = uuid4()
    async with bank.database.acquire() as other, other.transaction():
        await lock_sender(other, sender)
        async with asyncio.timeout(5):
            event = await bank.pay(Mode.SHADOW, sender, "5000.00")

    await assert_only_the_old_result(bank, event, caplog)


async def test_shadow_survives_a_new_result_that_the_database_refuses(
    bank: Bank, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
):
    monkeypatch.setattr(score_transfer_service_impl.new_rules, "score",
                        lambda *_: NewResult(-1, Decision.APPROVE, ()))

    event = await bank.pay(Mode.SHADOW, uuid4(), "5000.00")

    await assert_only_the_old_result(bank, event, caplog)


async def test_shadow_uses_the_first_decision_when_the_time_is_up_just_after_it_was_saved(
    bank: Bank, monkeypatch: pytest.MonkeyPatch
):
    save = PostgresDecisionStore.add_if_new_from_history

    async def saves_but_answers_too_late(*args: Any) -> None:
        assert await save(*args) is not None
        await asyncio.Event().wait()

    monkeypatch.setattr(PostgresDecisionStore, "add_if_new_from_history", saves_but_answers_too_late)
    monkeypatch.setattr(SHADOW_SECONDS, 0.5)

    # pay() also checks that exactly one event was published.
    event = await bank.pay(Mode.SHADOW, uuid4(), "5000.00")

    [row] = await bank.database.fetch("SELECT * FROM decisions")
    assert (row["new_failed"], row["new_decision"], row["new_reasons"]) == (
        False, "REVIEW", ["NEW_RECIPIENT", "NEW_ACCOUNT_LARGE"])
    assert json.loads(row["event"]) == event
    assert [entry for entry, _ in await audit(bank, event)] == ["REVIEW", "REPUBLISHED"]


async def test_shadow_logs_the_kind_of_error_without_its_content(
    bank: Bank, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
):
    monkeypatch.setattr(score_transfer_service_impl.new_rules, "score", broken_rule)

    event = await bank.pay(Mode.SHADOW, uuid4(), "5000.00")

    await assert_only_the_old_result(bank, event, caplog)
    assert "ZeroDivisionError" in caplog.text
    assert "secret-marker" not in caplog.text


async def assert_only_the_old_result(
    bank: Bank, event: dict[str, Any], log: pytest.LogCaptureFixture
) -> None:
    data = event["data"]
    assert (data["decision"], data["decidedBy"], data["score"], data["reasons"]) == (
        "REVIEW", "OLD", None, ["AMOUNT_AT_OR_OVER_LIMIT"])
    row = await bank.row(event)
    assert (row["mode"], row["final_decision"], row["new_failed"]) == ("SHADOW", "REVIEW", True)
    assert (row["new_decision"], row["new_score"], row["new_reasons"]) == (None, None, None)
    for table in ("transfer_history", "audit_log"):
        assert await bank.database.fetchval(f"SELECT count(*) FROM {table}") == 1
    [record] = [record for record in log.records if record.levelno >= logging.WARNING]
    assert data["transferId"] not in record.getMessage()
    assert data["senderAccountId"] not in record.getMessage()


async def test_live_saves_nothing_when_the_rules_fail_so_the_event_is_tried_again(
    bank: Bank, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(score_transfer_service_impl.new_rules, "score", broken_rule)

    with pytest.raises(ZeroDivisionError):
        await bank.pay(Mode.LIVE, uuid4(), "100.00")

    for table in ("decisions", "transfer_history", "audit_log"):
        assert await bank.database.fetchval(f"SELECT count(*) FROM {table}") == 0


async def test_legacy_neither_reads_the_history_nor_waits_for_the_lock(bank: Bank, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr(READ_HISTORY, "SELECT 1 / 0")
    sender = uuid4()
    async with bank.database.acquire() as other, other.transaction():
        await lock_sender(other, sender)
        async with asyncio.timeout(2):
            event = await bank.pay(Mode.LEGACY, sender, "100.00")

    row = await bank.row(event)
    assert (row["mode"], row["new_decision"], row["new_failed"]) == ("LEGACY", None, False)
    assert await bank.database.fetchval("SELECT count(*) FROM transfer_history") == 1


# --- The safeguard


@pytest.mark.parametrize(
    ("amount", "expected", "reasons"),
    [("4999.99", (0, "APPROVE"), []), ("5000.00", (0, "REVIEW"), ["AMOUNT_AT_OR_OVER_LIMIT"]),
     ("9000.00", (0, "REVIEW"), ["AMOUNT_AT_OR_OVER_LIMIT"])],
)
async def test_live_sends_5000_or_more_to_a_person_and_keeps_what_the_rules_said(
    bank: Bank, amount: str, expected: tuple[int, str], reasons: list[str]
):
    friend = uuid4()
    sender = await bank.regular_customer("4000.00", friend)

    event = await bank.pay(Mode.LIVE, sender, amount, friend)

    assert outcome(event) == expected
    assert event["data"]["reasons"] == reasons
    row = await bank.row(event)
    assert (row["new_decision"], row["new_score"], row["new_reasons"]) == ("APPROVE", 0, [])
    assert await audit(bank, event) == [(expected[1], ",".join(reasons) or None)]


async def test_a_block_above_5000_stays_a_block(bank: Bank):
    sender = await bank.regular_customer("200.00")
    events = [await bank.pay(Mode.LIVE, sender, "6000.00") for _ in range(6)]

    assert outcome(events[-1]) == (80, "BLOCK")
    assert events[-1]["data"]["reasons"] == ["NEW_RECIPIENT", "HIGH_VELOCITY", "AMOUNT_UNUSUAL"]
    assert await audit(bank, events[-1]) == [("BLOCK", "NEW_RECIPIENT,HIGH_VELOCITY,AMOUNT_UNUSUAL")]


async def test_an_approval_keeps_the_reasons_that_fired(bank: Bank):
    event = await bank.pay(Mode.LIVE, uuid4(), "100.00")

    assert (outcome(event), event["data"]["reasons"]) == ((15, "APPROVE"), ["NEW_RECIPIENT"])
    assert await audit(bank, event) == [("APPROVE", "NEW_RECIPIENT")]


async def audit(bank: Bank, event: dict[str, Any]) -> list[tuple[str, str | None]]:
    rows = await bank.database.fetch("SELECT outcome, reason_code FROM audit_log WHERE entity_id = $1 ORDER BY id",
                                     UUID(event["data"]["transferId"]))
    return [(row["outcome"], row["reason_code"]) for row in rows]


# --- Repeats, two services and time


@pytest.mark.parametrize("later", Mode)
@pytest.mark.parametrize("first", Mode)
async def test_a_payment_keeps_its_decision_when_the_mode_changes(bank: Bank, first: Mode, later: Mode):
    sender = await bank.regular_customer("200.00")
    request = ScoreRequest(Transfer(uuid4(), sender, uuid4(), Money(Decimal("3000.00"))), NOW, uuid4())

    decided = await bank.score(first, request)
    repeated = await bank.score(later, request)

    assert repeated == decided
    assert (await bank.row(decided))["mode"] == first
    assert await bank.database.fetchval("SELECT count(*) FROM decisions") == 21
    assert [entry for entry, _ in await audit(bank, decided)] == [decided["data"]["decision"], "REPUBLISHED"]


@pytest.mark.parametrize("mode", [Mode.SHADOW, Mode.LIVE])
async def test_two_services_never_miss_the_sixth_payment(bank: Bank, mode: Mode):
    sender = await bank.regular_customer("200.00")

    events = await asyncio.gather(*(bank.pay(mode, sender, "200.00") for _ in range(6)))

    results = [(await bank.row(event))["new_reasons"] for event in events]
    assert sum("HIGH_VELOCITY" in reasons for reasons in results) == 1


async def test_the_same_payment_at_the_same_time_is_decided_once(bank: Bank):
    request = ScoreRequest(Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal("100.00"))), NOW, uuid4())

    events = await asyncio.gather(*(bank.score(Mode.LIVE, request) for _ in range(6)))

    assert all(event == events[0] for event in events)
    assert await bank.database.fetchval("SELECT count(*) FROM decisions") == 1


async def test_other_senders_do_not_wait_for_a_lock(bank: Bank):
    async with bank.database.acquire() as other, other.transaction():
        await lock_sender(other, uuid4())
        async with asyncio.timeout(2):
            await bank.pay(Mode.LIVE, uuid4(), "100.00")


async def test_payments_that_waited_during_an_outage_are_scored_by_their_own_time(bank: Bank):
    sender = await bank.regular_customer("200.00")
    # Handled within a second here, but the customer made one every 3 minutes.
    events = [await bank.pay(Mode.LIVE, sender, "200.00", at=NOW + timedelta(minutes=3 * number))
              for number in range(20)]

    assert all("HIGH_VELOCITY" not in event["data"]["reasons"] for event in events)


@pytest.mark.parametrize("time", ["0001-01-01T00:05:00Z", "9999-12-31T23:59:59.999999999Z"])
async def test_live_scores_an_event_at_the_edge_of_the_calendar(bank: Bank, time: str):
    """The contract accepts these times, so they must not be tried again forever."""
    sender = str(uuid4())
    requests = [read_requested_event(encode(requested(amount="4600.00", senderAccountId=sender, occurredAt=time)))
                for _ in range(3)]

    events = [await bank.score(Mode.LIVE, request) for request in requests]

    # The earlier two are at the same moment, so they count in the 24 hours of the third.
    assert ["JUST_UNDER_LIMIT" in event["data"]["reasons"] for event in events] == [False, False, True]


async def test_a_fast_series_long_ago_is_still_a_fast_series(bank: Bank):
    sender = await bank.regular_customer("200.00")
    events = [await bank.pay(Mode.LIVE, sender, "200.00", at=NOW - timedelta(days=3, seconds=-number))
              for number in range(6)]

    assert ["HIGH_VELOCITY" in event["data"]["reasons"] for event in events] == [False] * 5 + [True]
