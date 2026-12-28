import asyncio
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

import asyncpg
import pytest

from app.domain.money import Money
from app.domain.old_rule import decide
from app.domain.refused_event import RefusedEvent
from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.enums.mode import Mode
from app.enums.refusal_reason import RefusalReason
from app.repository import migration_runner
from app.repository.postgres_comparison_reader import NEWEST_DISAGREEMENTS
from app.repository.postgres_decision_store import PostgresDecisionStore
from app.repository.postgres_refused_event_log import PostgresRefusedEventLog
from tests.conftest import PASSWORD
from tests.world import eventually


def a_request(amount: str = "5000.00") -> ScoreRequest:
    return ScoreRequest(Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal(amount))), datetime.now(UTC), uuid4())


async def save(database: asyncpg.Pool, request: ScoreRequest, event: str = "event") -> bool:
    verdict = Verdict(Mode.LEGACY, decide(request.transfer.amount))
    return await PostgresDecisionStore(database).add_if_new(request, verdict, event)


async def test_services_that_start_together_apply_each_migration_once(database: asyncpg.Pool):
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(5)))
    await migration_runner.migrate(database)

    applied = await database.fetch("SELECT version FROM schema_migrations")
    assert [row["version"] for row in applied] == [
        "001_create_tables", "002_new_rules", "003_refused_events", "004_comparison", "005_summaries",
        "006_ai_calls"]


async def test_a_failed_migration_leaves_nothing_behind(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    (tmp_path / "001_good.sql").write_text("CREATE TABLE good (id int);")
    (tmp_path / "002_bad.sql").write_text("CREATE TABLE half (id int); SELECT 1 / 0;")
    monkeypatch.setattr(migration_runner, "MIGRATIONS", tmp_path)

    with pytest.raises(asyncpg.DivisionByZeroError):
        await migration_runner.migrate(database)

    assert await database.fetchval("SELECT to_regclass('good') IS NOT NULL AND to_regclass('half') IS NULL")
    assert await database.fetchval("SELECT string_agg(version, ',') FROM schema_migrations") == "001_good"


async def test_a_migration_may_take_longer_than_a_normal_query(
    database: asyncpg.Pool, postgres_port: int, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    """Otherwise the start would give up and begin again, without end, once a table is large enough."""
    (tmp_path / "001_slow.sql").write_text("SELECT pg_sleep(1);")
    monkeypatch.setattr(migration_runner, "MIGRATIONS", tmp_path)
    name = await database.fetchval("SELECT current_database()")
    async with asyncpg.create_pool(host="127.0.0.1", port=postgres_port, user="postgres", password=PASSWORD,
                                   database=name, min_size=0, command_timeout=0.5) as impatient:
        await migration_runner.migrate(impatient)

    assert await database.fetchval("SELECT version FROM schema_migrations") == "001_slow"


async def test_saves_the_decision_the_history_and_the_audit_entry(database: asyncpg.Pool):
    await migration_runner.migrate(database)
    request = a_request()

    assert await save(database, request, "the event")

    decision = await database.fetchrow("SELECT * FROM decisions")
    assert (decision["old_decision"], decision["final_decision"]) == ("REVIEW", "REVIEW")
    assert (decision["decided_by"], decision["mode"], decision["event"]) == ("OLD", "LEGACY", "the event")
    history = await database.fetchrow("SELECT * FROM transfer_history")
    assert history["transfer_id"] == request.transfer.id
    assert history["amount"] == Decimal("5000.00")
    assert history["requested_at"] == request.occurred_at
    audit = await database.fetchrow("SELECT * FROM audit_log")
    assert (audit["actor"], audit["action"], audit["entity_type"]) == ("fraud-service", "SCORE_TRANSFER", "TRANSFER")
    assert (audit["entity_id"], audit["correlation_id"]) == (request.transfer.id, request.correlation_id)
    assert (audit["outcome"], audit["reason_code"]) == ("REVIEW", "AMOUNT_AT_OR_OVER_LIMIT")


async def test_the_saved_transfer_and_event_come_back_unchanged(database: asyncpg.Pool):
    await migration_runner.migrate(database)
    request = a_request("9999999999999.99")
    await save(database, request, '{ "spaces":  "kept" }')

    saved = await PostgresDecisionStore(database).find(request.transfer.id)

    assert saved.transfer == request.transfer
    assert saved.event == '{ "spaces":  "kept" }'


async def test_a_transfer_gets_one_decision_even_when_saved_at_the_same_time(database: asyncpg.Pool):
    await migration_runner.migrate(database)
    request = a_request()

    saved = await asyncio.gather(*(save(database, request, f"event {number}") for number in range(8)))

    assert saved.count(True) == 1
    for table in ("decisions", "transfer_history", "audit_log"):
        assert await database.fetchval(f"SELECT count(*) FROM {table}") == 1


@pytest.mark.parametrize("broken", ["audit_log", "transfer_history"])
async def test_saves_all_three_rows_or_none(database: asyncpg.Pool, broken: str):
    await migration_runner.migrate(database)
    await database.execute(f"ALTER TABLE {broken} RENAME TO gone")

    with pytest.raises(asyncpg.UndefinedTableError):
        await save(database, a_request())

    assert await database.fetchval("SELECT count(*) FROM decisions") == 0
    assert await database.fetchval("SELECT count(*) FROM gone") == 0


@pytest.mark.parametrize("change", ["UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log", "TRUNCATE audit_log"])
async def test_the_audit_log_refuses_changes(database: asyncpg.Pool, change: str):
    await migration_runner.migrate(database)
    await save(database, a_request())

    with pytest.raises(asyncpg.RaiseError, match="insert-only"):
        await database.execute(change)

    assert await database.fetchval("SELECT count(*) FROM audit_log") == 1


# --- Migration 002, and what the database itself refuses


async def migrate_only(
    names: list[str], database: asyncpg.Pool, folder: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    for name in names:
        (folder / name).write_bytes((migration_runner.MIGRATIONS / name).read_bytes())
    with monkeypatch.context() as patch:
        patch.setattr(migration_runner, "MIGRATIONS", folder)
        await migration_runner.migrate(database)


# What the version before this migration writes. An old service can still run for a moment beside a new one.
OLD_VERSION_SAVES = """
    WITH decision AS (
        INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at)
        VALUES ($1, $2, $2, 'OLD', 'LEGACY', 'old event', now()) RETURNING transfer_id
    )
    INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id)
    SELECT now(), 'fraud-service', 'SCORE_TRANSFER', 'TRANSFER', transfer_id, $2, $3, gen_random_uuid() FROM decision
"""
OLD_ROWS = [("APPROVE", None), ("REVIEW", "AMOUNT_AT_OR_OVER_LIMIT")]


async def test_decisions_from_before_the_new_rules_stay_as_they_are(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    await migrate_only(["001_create_tables.sql"], database, tmp_path, monkeypatch)
    for decision, reason in OLD_ROWS:
        await database.execute(OLD_VERSION_SAVES, uuid4(), decision, reason)
    await database.execute(
        "INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, correlation_id) "
        "VALUES (now(), 'fraud-service', 'SCORE_TRANSFER', 'TRANSFER', $1, 'REPUBLISHED', $1)", uuid4())
    decisions = await database.fetch("SELECT * FROM decisions ORDER BY transfer_id")
    audit = await database.fetch("SELECT * FROM audit_log ORDER BY id")

    # Two new services start at once.
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(2)))

    migrated = await database.fetch("SELECT * FROM decisions ORDER BY transfer_id")
    new_columns = {"new_decision": None, "new_score": None, "new_reasons": None, "new_failed": False}
    assert [dict(row) for row in migrated] == [dict(row) | new_columns for row in decisions]
    migrated_audit = await database.fetch("SELECT * FROM audit_log ORDER BY id")
    assert [dict(row) for row in migrated_audit] == [dict(row) | {"event_position": None} for row in audit]
    for decision, reason in OLD_ROWS:
        await database.execute(OLD_VERSION_SAVES, uuid4(), decision, reason)


GOOD_DECISIONS = {
    "legacy": ("LEGACY", "OLD", "APPROVE", "APPROVE", None, None, None, False),
    "shadow": ("SHADOW", "OLD", "APPROVE", "APPROVE", "BLOCK", 80, ["A"], False),
    "shadow without a new result": ("SHADOW", "OLD", "REVIEW", "REVIEW", None, None, None, True),
    "live": ("LIVE", "NEW", "APPROVE", "BLOCK", "BLOCK", 80, ["A"], False),
    "live with the safeguard": ("LIVE", "NEW", "REVIEW", "REVIEW", "APPROVE", 0, [], False),
}
BAD_DECISIONS = {
    "unknown mode": ("OTHER", "OLD", "APPROVE", "APPROVE", None, None, None, False),
    "legacy decided by the new rules": ("LEGACY", "NEW", "APPROVE", "APPROVE", None, None, None, False),
    "legacy with a new result": ("LEGACY", "OLD", "APPROVE", "APPROVE", "APPROVE", 0, [], False),
    "legacy that failed": ("LEGACY", "OLD", "APPROVE", "APPROVE", None, None, None, True),
    "legacy with another decision": ("LEGACY", "OLD", "APPROVE", "REVIEW", None, None, None, False),
    "the old rule never blocks": ("LEGACY", "OLD", "BLOCK", "BLOCK", None, None, None, False),
    "shadow that uses the new result": ("SHADOW", "OLD", "APPROVE", "BLOCK", "BLOCK", 80, ["A"], False),
    "shadow decided by the new rules": ("SHADOW", "NEW", "APPROVE", "APPROVE", "APPROVE", 0, [], False),
    "shadow without a result or a failure": ("SHADOW", "OLD", "APPROVE", "APPROVE", None, None, None, False),
    "shadow with a result and a failure": ("SHADOW", "OLD", "APPROVE", "APPROVE", "APPROVE", 0, [], True),
    "live decided by the old rule": ("LIVE", "OLD", "APPROVE", "APPROVE", "APPROVE", 0, [], False),
    "live without a new result": ("LIVE", "NEW", "APPROVE", "APPROVE", None, None, None, False),
    "live that failed": ("LIVE", "NEW", "APPROVE", "APPROVE", "APPROVE", 0, [], True),
    "live that ignores the new result": ("LIVE", "NEW", "APPROVE", "APPROVE", "BLOCK", 80, ["A"], False),
    "live without the safeguard": ("LIVE", "NEW", "REVIEW", "APPROVE", "APPROVE", 0, [], False),
    "a safeguard that was not needed": ("LIVE", "NEW", "APPROVE", "REVIEW", "APPROVE", 0, [], False),
    "a result without a score": ("SHADOW", "OLD", "APPROVE", "APPROVE", "APPROVE", None, [], False),
    "a result without reasons": ("SHADOW", "OLD", "APPROVE", "APPROVE", "APPROVE", 0, None, False),
    "a block with an empty list": ("SHADOW", "OLD", "APPROVE", "APPROVE", "BLOCK", 80, [], False),
    "a negative score": ("SHADOW", "OLD", "APPROVE", "APPROVE", "APPROVE", -1, [], False),
}


async def insert_decision(database: asyncpg.Pool, row: tuple[object, ...]) -> None:
    await database.execute(
        """
        INSERT INTO decisions (transfer_id, event, decided_at, mode, decided_by, old_decision, final_decision,
                               new_decision, new_score, new_reasons, new_failed)
        VALUES (gen_random_uuid(), 'event', now(), $1, $2, $3, $4, $5, $6, $7, $8)
        """, *row)


async def test_the_database_accepts_only_results_that_fit_the_mode(database: asyncpg.Pool):
    await migration_runner.migrate(database)

    for row in GOOD_DECISIONS.values():
        await insert_decision(database, row)
    for name, row in BAD_DECISIONS.items():
        with pytest.raises(asyncpg.CheckViolationError):
            await insert_decision(database, row)
            pytest.fail(f"The database accepted: {name}")


async def test_the_audit_log_accepts_only_reasons_that_fit_the_outcome(database: asyncpg.Pool):
    await migration_runner.migrate(database)

    async def insert(outcome: str, reasons: str | None) -> None:
        await database.execute(
            "INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, "
            "correlation_id) VALUES (now(), 'a', 'b', 'c', gen_random_uuid(), $1, $2, gen_random_uuid())",
            outcome, reasons)

    for outcome, reasons in [("APPROVE", None), ("APPROVE", "A"), ("REVIEW", "A,B_2"), ("BLOCK", "A,B,C"),
                             ("REPUBLISHED", None)]:
        await insert(outcome, reasons)
    for outcome, reasons in [("REVIEW", None), ("BLOCK", None), ("REPUBLISHED", "A"), ("APPROVE", ""),
                             ("BLOCK", "A,"), ("BLOCK", "a b"), ("OTHER", "A"),
                             ("REFUSED", "A"), ("REFUSED", None)]:
        with pytest.raises(asyncpg.CheckViolationError):
            await insert(outcome, reasons)
            pytest.fail(f"The database accepted: {outcome} {reasons}")


# --- Migration 003, and the entries of refused events


def a_refused_event(offset: int = 17) -> RefusedEvent:
    return RefusedEvent("transfer.requested", 3, offset, b"key", b"secret-marker", RefusalReason.UNREADABLE_EVENT, None)


async def test_entries_of_the_version_before_stay_and_it_can_still_write(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    await migrate_only(["001_create_tables.sql", "002_new_rules.sql"], database, tmp_path, monkeypatch)
    for decision, reason in OLD_ROWS:
        await database.execute(OLD_VERSION_SAVES, uuid4(), decision, reason)
    before = await database.fetch("SELECT * FROM audit_log ORDER BY id")

    await migration_runner.migrate(database)

    after = await database.fetch("SELECT * FROM audit_log ORDER BY id")
    assert [dict(row) for row in after] == [dict(row) | {"event_position": None} for row in before]
    for decision, reason in OLD_ROWS:
        await database.execute(OLD_VERSION_SAVES, uuid4(), decision, reason)


async def test_a_refused_event_gets_one_entry_even_when_recorded_at_the_same_time(database: asyncpg.Pool):
    await migration_runner.migrate(database)

    await asyncio.gather(*(PostgresRefusedEventLog(database).add_if_new(a_refused_event()) for _ in range(8)))
    await PostgresRefusedEventLog(database).add_if_new(a_refused_event(offset=18))

    rows = await database.fetch("SELECT * FROM audit_log ORDER BY id")
    assert [row["event_position"] for row in rows] == ["transfer.requested/3/17", "transfer.requested/3/18"]
    assert (rows[0]["outcome"], rows[0]["reason_code"]) == ("REFUSED", "UNREADABLE_EVENT")
    assert "secret-marker" not in str(rows)
    for change in ("UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log"):
        with pytest.raises(asyncpg.RaiseError, match="insert-only"):
            await database.execute(change)


async def test_only_a_refused_event_has_a_position(database: asyncpg.Pool):
    await migration_runner.migrate(database)

    async def insert(action: str, outcome: str, reason: str | None, position: str | None) -> None:
        await database.execute(
            "INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, "
            "correlation_id, event_position) VALUES (now(), 'a', $1, 'c', gen_random_uuid(), $2, $3, "
            "gen_random_uuid(), $4)", action, outcome, reason, position)

    await insert("READ_EVENT", "REFUSED", "A", "x" * 300)
    for row in [
        ("READ_EVENT", "REFUSED", None, "t/0/1"),
        ("READ_EVENT", "REFUSED", "a b", "t/0/1"),
        ("READ_EVENT", "REFUSED", "A", None),
        ("READ_EVENT", "APPROVE", None, "t/0/1"),
        ("READ_EVENT", "APPROVE", None, None),
        ("SCORE_TRANSFER", "REFUSED", "A", "t/0/1"),
        ("SCORE_TRANSFER", "REFUSED", "A", None),
        ("SCORE_TRANSFER", "APPROVE", None, "t/0/1"),
        ("SCORE_TRANSFER", "REVIEW", None, None),
    ]:
        with pytest.raises(asyncpg.CheckViolationError):
            await insert(*row)
            pytest.fail(f"The database accepted: {row}")


# --- Migration 004, and the entries of refused comparisons


async def insert_reading(
    database: asyncpg.Pool, action: str, outcome: str, reason: str | None, position: str | None
) -> None:
    await database.execute(
        "INSERT INTO audit_log (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, "
        "correlation_id, event_position) VALUES (now(), 'a', $1, 'USER', gen_random_uuid(), $2, $3, "
        "gen_random_uuid(), $4)", action, outcome, reason, position)


async def test_a_refused_comparison_has_a_reason_and_no_position(database: asyncpg.Pool):
    await migration_runner.migrate(database)

    # Twice, because the same person can be refused more than once.
    for _ in range(2):
        await insert_reading(database, "READ_COMPARISON", "REFUSED", "WRONG_ROLE", None)
    for row in [
        ("READ_COMPARISON", "REFUSED", None, None),
        ("READ_COMPARISON", "REFUSED", "WRONG_ROLE", "t/0/1"),
        ("READ_COMPARISON", "APPROVE", None, None),
        ("READ_COMPARISON", "APPROVE", None, "t/0/1"),
        ("READ_COMPARISON", "REPUBLISHED", None, None),
        ("READ_OTHER", "REFUSED", "WRONG_ROLE", None),
    ]:
        with pytest.raises(asyncpg.CheckViolationError):
            await insert_reading(database, *row)
            pytest.fail(f"The database accepted: {row}")


async def test_migration_004_changes_no_row_and_the_version_before_can_still_write(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    await migrate_only(["001_create_tables.sql", "002_new_rules.sql", "003_refused_events.sql"],
                       database, tmp_path, monkeypatch)

    async def write_as_before(offset: int) -> None:
        for row in GOOD_DECISIONS.values():
            await insert_decision(database, row)
        await save(database, a_request())
        await PostgresRefusedEventLog(database).add_if_new(a_refused_event(offset))

    async def rows() -> list[list[asyncpg.Record]]:
        return [await database.fetch(f"SELECT * FROM {table} ORDER BY 1")
                for table in ("decisions", "transfer_history", "audit_log")]

    await write_as_before(offset=1)
    before = await rows()

    # Two new services start at once.
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(2)))

    assert await rows() == before
    await write_as_before(offset=2)


async def test_migration_004_waits_for_a_payment_that_is_being_saved(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    """Both take the tables in the same order. The other way round, each would wait for the other."""
    await migrate_only(["001_create_tables.sql", "002_new_rules.sql", "003_refused_events.sql"],
                       database, tmp_path, monkeypatch)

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

    assert await database.fetchval("SELECT count(*) FROM audit_log") == 1


async def test_the_newest_differences_come_from_the_index(database: asyncpg.Pool):
    await migration_runner.migrate(database)
    async with database.acquire() as connection, connection.transaction():
        # PostgreSQL reads a small table without an index, so this asks whether it could use one.
        await connection.execute("SET LOCAL enable_seqscan = off; SET LOCAL enable_sort = off")
        plan = await connection.fetch("EXPLAIN " + NEWEST_DISAGREEMENTS.replace("$1", "101"))

    text = "\n".join(row[0] for row in plan)
    assert "decisions_that_differ" in text
    assert "Sort" not in text
