import asyncio
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path
from uuid import uuid4

import asyncpg
import pytest

from app.domain.money import Money
from app.domain.old_rule import decide
from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.enums.mode import Mode
from app.repository import migration_runner
from app.repository.postgres_decision_store import PostgresDecisionStore


def a_request(amount: str = "5000.00") -> ScoreRequest:
    return ScoreRequest(Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal(amount))), datetime.now(UTC), uuid4())


async def save(database: asyncpg.Pool, request: ScoreRequest, event: str = "event") -> bool:
    verdict = Verdict(Mode.LEGACY, decide(request.transfer.amount))
    return await PostgresDecisionStore(database).add_if_new(request, verdict, event)


async def test_services_that_start_together_apply_each_migration_once(database: asyncpg.Pool):
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(5)))
    await migration_runner.migrate(database)

    applied = await database.fetch("SELECT version FROM schema_migrations")
    assert [row["version"] for row in applied] == ["001_create_tables", "002_new_rules"]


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


async def migrate_only_001(database: asyncpg.Pool, folder: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    first = migration_runner.MIGRATIONS / "001_create_tables.sql"
    (folder / first.name).write_bytes(first.read_bytes())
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
    await migrate_only_001(database, tmp_path, monkeypatch)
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
    assert await database.fetch("SELECT * FROM audit_log ORDER BY id") == audit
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
                             ("BLOCK", "A,"), ("BLOCK", "a b"), ("OTHER", "A")]:
        with pytest.raises(asyncpg.CheckViolationError):
            await insert(outcome, reasons)
            pytest.fail(f"The database accepted: {outcome} {reasons}")
