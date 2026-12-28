"""The facts, the saved summary and its deletion, with a real PostgreSQL."""
import asyncio
import logging
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.config import daily_job
from app.domain import new_rules, old_rule
from app.domain.caller import Caller
from app.domain.case_summary import KEEP, CaseFacts, CaseSummary, SavedSummary, plain_summary
from app.domain.errors import SummaryNotFound, SummaryUnavailable
from app.domain.money import Money
from app.domain.new_rules import NewResult
from app.domain.old_rule import AMOUNT_AT_OR_OVER_LIMIT
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.enums.decision import Decision
from app.enums.mode import Mode
from app.messaging.scored_event import write_scored_event
from app.repository import migration_runner
from app.repository.postgres_decision_store import PostgresDecisionStore
from app.repository.postgres_refused_event_log import PostgresRefusedEventLog
from app.repository.postgres_summary_store import PostgresSummaryStore
from app.service.impl.case_summary_service_impl import CaseSummaryServiceImpl
from app.service.impl.plain_summary_writer import PlainSummaryWriter
from app.service.summary_writer import SummaryWriter
from tests.conftest import PASSWORD
from tests.test_database import (
    GOOD_DECISIONS, a_refused_event, insert_decision, insert_reading, migrate_only, save as save_old,
)
from tests.world import eventually

NOW = datetime(2026, 12, 27, 8, 0, 0, 123456, tzinfo=UTC)
SENDER, RECIPIENT = uuid4(), uuid4()
SERVICE = Caller(UUID("d0000000-0000-4000-8000-000000000001"), frozenset({"internal"}))
MOMENT = timedelta(microseconds=1)


async def score(
    database: asyncpg.Pool, amount: str = "5000.00", ago: timedelta = timedelta(), mode: Mode = Mode.LIVE,
    recipient: UUID = RECIPIENT, new: NewResult | None = None,
) -> tuple[ScoreRequest, SenderHistory]:
    """Decides and saves exactly as the service does, and also returns the history that the rules were given."""
    request = ScoreRequest(Transfer(uuid4(), SENDER, recipient, Money(Decimal(amount))), NOW - ago, uuid4())
    seen: list[SenderHistory] = []

    def decide(history: SenderHistory) -> tuple[Verdict, str]:
        seen.append(history)
        result = None if mode is Mode.LEGACY else new or new_rules.score(request.transfer, history)
        verdict = Verdict(mode, old_rule.decide(request.transfer.amount), result)
        return verdict, write_scored_event(request, verdict)

    await PostgresDecisionStore(database).add_if_new_from_history(request, decide)
    return request, seen[0]


async def facts(database: asyncpg.Pool, request: ScoreRequest) -> CaseFacts:
    payment = await PostgresSummaryStore(database).find_held_payment(request.transfer.id)
    assert payment is not None
    assert payment.correlation_id == request.correlation_id
    return payment.facts


def service(database: asyncpg.Pool, writer: SummaryWriter | None = None) -> CaseSummaryServiceImpl:
    return CaseSummaryServiceImpl(PostgresSummaryStore(database), writer or PlainSummaryWriter())


async def counts(database: asyncpg.Pool) -> tuple[int, int]:
    """How many summaries there are, and how many audit entries about writing one."""
    return (await database.fetchval("SELECT count(*) FROM summaries"),
            await database.fetchval("SELECT count(*) FROM audit_log WHERE action = 'WRITE_SUMMARY'"))


# --- The facts


@pytest.mark.parametrize("mode", [Mode.LEGACY, Mode.SHADOW])
async def test_the_old_check_decided_so_only_its_reason_counts(saved: asyncpg.Pool, mode: Mode):
    request, history = await score(saved, mode=mode)

    assert await facts(saved, request) == CaseFacts(
        request.transfer.amount, None, (AMOUNT_AT_OR_OVER_LIMIT,), history)


async def test_in_live_the_new_rules_give_the_reasons_and_the_score(saved: asyncpg.Pool):
    request, history = await score(saved, "3000.01")

    assert await facts(saved, request) == CaseFacts(
        request.transfer.amount, 45, ("NEW_RECIPIENT", "NEW_ACCOUNT_LARGE"), history)


async def test_the_reason_of_the_safeguard_is_there_too(saved: asyncpg.Pool):
    for _ in range(5):
        await score(saved, "2000.00")
    request, _ = await score(saved, "5000.00", recipient=uuid4(), ago=-timedelta(days=2))

    found = await facts(saved, request)

    assert (found.score, found.reasons) == (15, ("NEW_RECIPIENT", AMOUNT_AT_OR_OVER_LIMIT))


async def test_a_payment_that_nobody_held_has_no_facts(saved: asyncpg.Pool):
    approved, _ = await score(saved, "10.00")
    blocked, _ = await score(saved, "10.00", new=NewResult(80, Decision.BLOCK, ("HIGH_VELOCITY",)))

    for transfer_id in (approved.transfer.id, blocked.transfer.id, uuid4()):
        assert await PostgresSummaryStore(saved).find_held_payment(transfer_id) is None
        with pytest.raises(SummaryNotFound):
            await service(saved).summarize(transfer_id, SERVICE)
    assert await counts(saved) == (0, 0)


MINUTES, HOURS, AHEAD = timedelta(minutes=10), timedelta(hours=24), -timedelta(minutes=5)


@pytest.mark.parametrize(("ago", "attempts", "near_limit"), [
    (MINUTES - MOMENT, 1, 1), (MINUTES, 0, 1), (MINUTES + MOMENT, 0, 1),
    (HOURS - MOMENT, 0, 1), (HOURS, 0, 0), (HOURS + MOMENT, 0, 0),
    (AHEAD + MOMENT, 1, 1), (AHEAD, 1, 1), (AHEAD - MOMENT, 0, 0),
])
async def test_the_edges_of_the_windows_are_those_of_scoring(
    saved: asyncpg.Pool, ago: timedelta, attempts: int, near_limit: int
):
    await score(saved, "4600.00", ago)
    request, history = await score(saved)

    found = (await facts(saved, request)).history

    assert found == history
    assert (found.attempts_in_10_minutes, found.near_limit_in_24_hours) == (attempts, near_limit)


async def test_later_payments_change_nothing(saved: asyncpg.Pool):
    await score(saved, "100.00", timedelta(days=3), recipient=uuid4())
    await score(saved, "4600.00", timedelta(minutes=1), recipient=uuid4())
    request, history = await score(saved)
    summary = await facts(saved, request)

    # Saved later. The event times are before, at and after the payment, because events can arrive late.
    for ago in (timedelta(days=2), timedelta(minutes=1), timedelta(), -timedelta(minutes=1)):
        await score(saved, "4600.00", ago, Mode.LEGACY)

    assert await facts(saved, request) == summary
    assert summary.history == history
    assert (history.approved_count, history.knows_recipient) == (1, False)


# --- Saved once


async def test_saves_the_summary_and_its_audit_entry(saved: asyncpg.Pool):
    request, _ = await score(saved)

    first = await service(saved).summarize(request.transfer.id, SERVICE)

    assert first.summary == plain_summary(await facts(saved, request))
    audit = await saved.fetchrow("SELECT * FROM audit_log WHERE action = 'WRITE_SUMMARY'")
    assert (audit["actor"], audit["entity_type"], audit["entity_id"]) == (
        str(SERVICE.id), "TRANSFER", request.transfer.id)
    assert (audit["outcome"], audit["reason_code"], audit["event_position"]) == ("WRITTEN", None, None)
    assert (audit["correlation_id"], audit["occurred_at"]) == (request.correlation_id, first.created_at)
    for secret in ("5000", str(SENDER), str(RECIPIENT)):
        assert secret not in str(audit)


async def test_asking_again_returns_the_saved_summary(saved: asyncpg.Pool):
    request, _ = await score(saved)
    first = await service(saved).summarize(request.transfer.id, SERVICE)

    class Never:
        async def write(self, facts: CaseFacts) -> CaseSummary:
            pytest.fail("It was written again")

    assert await service(saved, Never()).summarize(request.transfer.id, SERVICE) == first
    assert await counts(saved) == (1, 1)


async def test_two_requests_at_the_same_moment_get_the_same_summary(saved: asyncpg.Pool):
    request, _ = await score(saved)
    both_wrote = asyncio.Barrier(2)

    class Together:
        """Goes on only when both requests are here, so both have seen that there is no summary."""

        async def write(self, facts: CaseFacts) -> CaseSummary:
            async with asyncio.timeout(10):
                await both_wrote.wait()
            return plain_summary(facts)

    summaries = service(saved, Together())
    one, other = await asyncio.gather(*(summaries.summarize(request.transfer.id, SERVICE) for _ in range(2)))

    assert one == other
    assert await counts(saved) == (1, 1)


async def test_without_an_audit_entry_there_is_no_summary(saved: asyncpg.Pool):
    request, _ = await score(saved)
    await saved.execute("ALTER TABLE audit_log ADD CONSTRAINT nothing CHECK (action <> 'WRITE_SUMMARY')")

    with pytest.raises(SummaryUnavailable):
        await service(saved).summarize(request.transfer.id, SERVICE)
    assert await counts(saved) == (0, 0)

    await saved.execute("ALTER TABLE audit_log DROP CONSTRAINT nothing")
    await service(saved).summarize(request.transfer.id, SERVICE)
    assert await counts(saved) == (1, 1)


# --- Gone within 30 days


async def test_deletes_only_summaries_older_than_29_days_and_keeps_the_audit_log(saved: asyncpg.Pool):
    store, days = PostgresSummaryStore(saved), KEEP
    kept = []
    for age in (days + MOMENT, days, days - MOMENT):
        request, _ = await score(saved)
        payment = await store.find_held_payment(request.transfer.id)
        await store.add_if_new(
            SavedSummary(request.transfer.id, plain_summary(payment.facts), NOW - age), SERVICE.id, uuid4())
        if age <= days:
            kept.append(request.transfer.id)
    entries = await saved.fetch("SELECT * FROM audit_log ORDER BY id")

    assert await store.delete_before(NOW - days) == 1

    assert {row["transfer_id"] for row in await saved.fetch("SELECT * FROM summaries")} == set(kept)
    assert await saved.fetch("SELECT * FROM audit_log ORDER BY id") == entries


def test_no_row_gets_older_than_30_days():
    """The privacy notice promises that, also if the job has just missed a row and then fails once."""
    longest_wait = timedelta(seconds=daily_job.NEXT_SECONDS + daily_job.RETRY_SECONDS)

    assert KEEP == timedelta(days=29)
    assert KEEP + longest_wait <= timedelta(days=30)


async def test_after_the_deletion_a_summary_can_be_written_again(saved: asyncpg.Pool):
    request, _ = await score(saved)
    first = await service(saved).summarize(request.transfer.id, SERVICE)
    await saved.execute("UPDATE summaries SET created_at = created_at - interval '30 days'")

    await service(saved).delete_expired()
    assert await counts(saved) == (0, 1)
    second = await service(saved).summarize(request.transfer.id, SERVICE)

    assert second.summary == first.summary
    assert await counts(saved) == (1, 2)


async def test_the_job_goes_on_after_a_failure(monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture):
    for wait in ("START_SECONDS", "RETRY_SECONDS", "NEXT_SECONDS"):
        monkeypatch.setattr(daily_job, wait, 0)
    runs = 0

    async def job() -> None:
        nonlocal runs
        runs += 1
        if runs == 1:
            raise SummaryUnavailable("secret-marker")

    async def ran_again() -> bool:
        return runs >= 3

    with caplog.at_level(logging.WARNING):
        task = asyncio.create_task(daily_job.run_daily("The test", job))
        await eventually(ran_again)
        task.cancel()

    assert caplog.text.count("The test failed: SummaryUnavailable") == 1
    assert "secret-marker" not in caplog.text


# --- Migration 005


async def test_the_database_accepts_only_audit_entries_that_fit(saved: asyncpg.Pool):
    good = [("WRITE_SUMMARY", "WRITTEN", None, None), ("WRITE_SUMMARY", "REFUSED", "WRONG_ROLE", None)]
    bad = [
        ("WRITE_SUMMARY", "WRITTEN", "A", None), ("WRITE_SUMMARY", "WRITTEN", None, "t/0/1"),
        ("WRITE_SUMMARY", "REFUSED", None, None), ("WRITE_SUMMARY", "REFUSED", "A", "t/0/1"),
        ("WRITE_SUMMARY", "APPROVE", None, None), ("SCORE_TRANSFER", "WRITTEN", None, None),
        ("READ_COMPARISON", "WRITTEN", None, None), ("READ_EVENT", "WRITTEN", None, "t/0/1"),
    ]
    for row in good:
        await insert_reading(saved, *row)
    for row in bad:
        with pytest.raises(asyncpg.CheckViolationError):
            await insert_reading(saved, *row)
            pytest.fail(f"The database accepted: {row}")


BEFORE_005 = ["001_create_tables.sql", "002_new_rules.sql", "003_refused_events.sql", "004_comparison.sql"]


async def test_migration_005_changes_no_row_and_the_version_before_can_still_write(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    await migrate_only(BEFORE_005, database, tmp_path, monkeypatch)

    async def write_as_before(offset: int) -> None:
        for row in GOOD_DECISIONS.values():
            await insert_decision(database, row)
        await save_old(database, ScoreRequest(
            Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal("5000.00"))), NOW, uuid4()))
        await PostgresRefusedEventLog(database).add_if_new(a_refused_event(offset))
        await insert_reading(database, "READ_COMPARISON", "REFUSED", "WRONG_ROLE", None)

    async def rows() -> list[list[asyncpg.Record]]:
        return [await database.fetch(f"SELECT * FROM {table} ORDER BY 1")
                for table in ("decisions", "transfer_history", "audit_log")]

    await write_as_before(offset=1)
    before = await rows()

    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(2)))

    assert await rows() == before
    await write_as_before(offset=2)


async def test_migration_005_waits_for_a_payment_that_is_being_saved(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    """Both take the tables in the same order. The other way round, each would wait for the other."""
    await migrate_only(BEFORE_005, database, tmp_path, monkeypatch)

    async def migration_waits() -> bool:
        return await database.fetchval("SELECT EXISTS (SELECT FROM pg_locks WHERE relation = 'decisions'::regclass "
                                       "AND NOT granted)")

    async with database.acquire() as scoring, scoring.transaction():
        await scoring.execute(
            "INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at) "
            "VALUES (gen_random_uuid(), 'APPROVE', 'APPROVE', 'OLD', 'LEGACY', 'event', now())")
        migrating = asyncio.create_task(migration_runner.migrate(database))
        await eventually(migration_waits, seconds=5)
        await scoring.execute(
            "INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, correlation_id) "
            "VALUES (now(), 'fraud-service', 'SCORE_TRANSFER', 'TRANSFER', gen_random_uuid(), 'APPROVE', "
            "gen_random_uuid())")
    await migrating


async def test_an_ordinary_user_can_do_the_work_but_not_change_a_summary(
    database: asyncpg.Pool, postgres_port: int
):
    """The other tests are a superuser, who may do everything. This one is set up like fraud_user."""
    name = await database.fetchval("SELECT current_database()")
    user = f"user_{uuid4().hex}"
    await database.execute(f"CREATE ROLE {user} LOGIN PASSWORD '{PASSWORD}' NOSUPERUSER")
    await database.execute(f"ALTER SCHEMA public OWNER TO {user}")
    async with asyncpg.create_pool(host="127.0.0.1", port=postgres_port, user=user, password=PASSWORD, database=name,
                                   min_size=0) as ordinary:
        await migration_runner.migrate(ordinary)
        request, _ = await score(ordinary)
        await service(ordinary).summarize(request.transfer.id, SERVICE)

        for change in ("UPDATE summaries SET what_happened = 'x'", "TRUNCATE summaries"):
            with pytest.raises(asyncpg.InsufficientPrivilegeError):
                await ordinary.execute(change)
        with pytest.raises(asyncpg.RaiseError, match="insert-only"):
            await ordinary.execute("DELETE FROM audit_log")
        assert await PostgresSummaryStore(ordinary).delete_before(datetime.now(UTC)) == 1
