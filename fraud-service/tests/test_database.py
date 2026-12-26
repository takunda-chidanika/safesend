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
from app.repository import migration_runner
from app.repository.postgres_decision_store import PostgresDecisionStore


def a_request(amount: str = "5000.00") -> ScoreRequest:
    return ScoreRequest(Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal(amount))), datetime.now(UTC), uuid4())


async def save(database: asyncpg.Pool, request: ScoreRequest, event: str = "event") -> bool:
    return await PostgresDecisionStore(database).add_if_new(request, decide(request.transfer.amount), event)


async def test_services_that_start_together_apply_each_migration_once(database: asyncpg.Pool):
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(5)))
    await migration_runner.migrate(database)

    applied = await database.fetch("SELECT version FROM schema_migrations")
    assert [row["version"] for row in applied] == ["001_create_tables"]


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
