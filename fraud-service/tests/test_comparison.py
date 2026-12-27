"""The comparison of the old and the new rules, with a real PostgreSQL."""
import asyncio
import time
from collections.abc import AsyncIterator
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.config.settings import Settings
from app.domain.comparison import Comparison, DecisionCounts, Disagreement, PairCount
from app.domain.errors import ComparisonUnavailable
from app.domain.money import Money
from app.domain.new_rules import NewResult
from app.domain.old_rule import AMOUNT_AT_OR_OVER_LIMIT, RuleResult
from app.domain.verdict import Verdict
from app.enums.decision import Decision
from app.enums.mode import Mode
from app.main import comparing, create_app, running
from app.repository import postgres_comparison_reader
from app.repository.migration_runner import migrate
from app.repository.postgres_comparison_reader import COUNT_DECISIONS, PostgresComparisonReader
from app.service.impl.comparison_service_impl import ComparisonServiceImpl
from tests.conftest import PASSWORD
from tests.door import Door
from tests.events import requested
from tests.world import World, eventually

NOW = datetime(2026, 12, 27, 18, 30, 0, 123456, tzinfo=UTC)
APPROVE, REVIEW, BLOCK = Decision
SLOW_QUERY = "SELECT pg_sleep(60)"


def verdict(mode: Mode, old: Decision, new: Decision | None = None) -> Verdict:
    result = None
    if new is not None:
        score = {APPROVE: 15, REVIEW: 45, BLOCK: 80}[new]
        result = NewResult(score, new, () if new is APPROVE else ("NEW_RECIPIENT", "NEW_ACCOUNT_LARGE"))
    return Verdict(mode, RuleResult(old, (AMOUNT_AT_OR_OVER_LIMIT,) if old is REVIEW else ()), result)


async def save(
    database: asyncpg.Pool | asyncpg.Connection, decided: Verdict, at: datetime = NOW, amount: str = "3500.00",
    transfer_id: UUID | None = None,
) -> None:
    """The rows that scoring saves, but at a time that the test chooses. One statement, so both rows or none."""
    new = decided.new
    await database.execute(
        """
        WITH decision AS (
            INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at,
                                   new_decision, new_score, new_reasons, new_failed)
            VALUES ($1, $2, $3, $4, $5, 'event', $6, $7, $8, $9, $10) RETURNING transfer_id
        )
        INSERT INTO transfer_history (transfer_id, sender_account_id, recipient_account_id, amount, requested_at)
        SELECT transfer_id, gen_random_uuid(), gen_random_uuid(), $11, now() FROM decision
        """,
        transfer_id or uuid4(), decided.old.decision, decided.final.decision, decided.decided_by, decided.mode, at,
        new and new.decision, new and new.score, new and new.reasons, decided.new_failed, Decimal(amount),
    )


async def compare(database: asyncpg.Pool, mode: Mode = Mode.SHADOW) -> Comparison:
    return await ComparisonServiceImpl(PostgresComparisonReader(database), mode).compare()


@pytest.fixture
async def saved(database: asyncpg.Pool) -> asyncpg.Pool:
    """A database with the tables of the service."""
    await migrate(database)
    return database


# --- The numbers


def test_the_counts_always_hold_the_six_pairs_in_the_same_order():
    counts = DecisionCounts(only_old_rule=80, new_rules_failed=2, by_pair={(REVIEW, BLOCK): 4, (APPROVE, APPROVE): 7})

    assert counts.pairs == (
        PairCount(APPROVE, APPROVE, 7), PairCount(APPROVE, REVIEW, 0), PairCount(APPROVE, BLOCK, 0),
        PairCount(REVIEW, APPROVE, 0), PairCount(REVIEW, REVIEW, 0), PairCount(REVIEW, BLOCK, 4))
    assert (counts.compared, counts.agreed, counts.total) == (11, 7, 93)


async def test_counts_every_pair_and_lists_the_four_that_differ(saved: asyncpg.Pool):
    # Another number for each pair, so that two of them cannot be mixed up.
    expected = (PairCount(APPROVE, APPROVE, 1), PairCount(APPROVE, REVIEW, 2), PairCount(APPROVE, BLOCK, 3),
                PairCount(REVIEW, APPROVE, 4), PairCount(REVIEW, REVIEW, 5), PairCount(REVIEW, BLOCK, 6))
    for pair in expected:
        for _ in range(pair.count):
            await save(saved, verdict(Mode.SHADOW, pair.old, pair.new))

    comparison = await compare(saved)

    counts = comparison.counts
    assert counts.pairs == expected
    assert (counts.compared, counts.agreed, counts.total) == (21, 6, 21)
    assert len(comparison.disagreements) == 15
    assert {(row.old_decision, row.new_decision) for row in comparison.disagreements} == {
        (APPROVE, REVIEW), (APPROVE, BLOCK), (REVIEW, APPROVE), (REVIEW, BLOCK)}


async def test_without_payments_everything_is_zero(saved: asyncpg.Pool):
    comparison = await compare(saved)

    assert [pair.count for pair in comparison.counts.pairs] == [0] * 6
    assert (comparison.counts.total, comparison.counts.compared, comparison.counts.agreed) == (0, 0, 0)
    assert (comparison.disagreements, comparison.has_more) == ((), False)


async def test_payments_without_a_new_result_are_counted_apart(saved: asyncpg.Pool):
    for _ in range(3):
        await save(saved, verdict(Mode.LEGACY, REVIEW))
    for _ in range(2):
        await save(saved, verdict(Mode.SHADOW, REVIEW))
    await save(saved, verdict(Mode.SHADOW, REVIEW, REVIEW))

    comparison = await compare(saved)

    counts = comparison.counts
    assert (counts.only_old_rule, counts.new_rules_failed, counts.compared, counts.total) == (3, 2, 1, 6)
    assert comparison.disagreements == ()


async def test_in_live_the_own_decision_of_the_new_rules_counts_and_not_the_safeguard(saved: asyncpg.Pool):
    # The new rules approve 9000.00 and the safeguard turns that into a review, as the old rule wanted.
    await save(saved, verdict(Mode.LIVE, REVIEW, APPROVE), amount="9000.00")

    comparison = await compare(saved, Mode.LIVE)

    assert (comparison.counts.compared, comparison.counts.agreed) == (1, 0)
    [row] = comparison.disagreements
    assert (row.old_decision, row.new_decision, row.final_decision) == (REVIEW, APPROVE, REVIEW)


@pytest.mark.parametrize("mode", Mode)
async def test_names_the_mode_that_runs_now_and_the_mode_of_each_row(saved: asyncpg.Pool, mode: Mode):
    await save(saved, verdict(Mode.SHADOW, APPROVE, REVIEW), NOW)
    await save(saved, verdict(Mode.LIVE, APPROVE, REVIEW), NOW - timedelta(seconds=1))

    comparison = await compare(saved, mode)

    assert comparison.mode is mode
    assert [row.mode for row in comparison.disagreements] == [Mode.SHADOW, Mode.LIVE]


# --- The list


async def test_a_difference_shows_both_decisions_and_nothing_that_leads_to_a_person(saved: asyncpg.Pool):
    await save(saved, verdict(Mode.SHADOW, APPROVE, REVIEW), amount="9999999999999.90")

    [row] = (await compare(saved)).disagreements

    # Every field is here, so an ID cannot be added without changing this test.
    assert row == Disagreement(
        decided_at=NOW, amount=Money(Decimal("9999999999999.90")), mode=Mode.SHADOW, old_decision=APPROVE,
        new_decision=REVIEW, new_score=45, new_reasons=("NEW_RECIPIENT", "NEW_ACCOUNT_LARGE"), final_decision=APPROVE)
    assert str(row.amount) == "9999999999999.90"
    assert row.decided_at.utcoffset() == timedelta(0)


async def test_an_approval_of_the_new_rules_can_have_no_reasons(saved: asyncpg.Pool):
    await save(saved, verdict(Mode.SHADOW, REVIEW, APPROVE))

    [row] = (await compare(saved)).disagreements

    assert row.new_reasons == ()


@pytest.mark.parametrize(("differences", "shown", "has_more"), [(99, 99, False), (100, 100, False), (101, 100, True)])
async def test_shows_the_newest_100(saved: asyncpg.Pool, differences: int, shown: int, has_more: bool):
    # The oldest is saved last, so the order of saving does not help.
    for age in range(differences):
        await save(saved, verdict(Mode.SHADOW, APPROVE, BLOCK), NOW - timedelta(seconds=age))
    # Agreeing payments are newer, and must not take a place in the list.
    await save(saved, verdict(Mode.SHADOW, APPROVE, APPROVE), NOW + timedelta(days=1))

    comparison = await compare(saved)

    assert [row.decided_at for row in comparison.disagreements] == [
        NOW - timedelta(seconds=age) for age in range(shown)]
    assert comparison.has_more is has_more
    assert comparison.counts.compared == differences + 1


async def test_payments_of_the_same_moment_always_come_in_the_same_order(saved: asyncpg.Pool):
    # The index has the right order already. Without it, only the query can give it.
    await saved.execute("DROP INDEX decisions_that_differ")
    # The amount shows which payment it is. IDs and amounts rise together, and are saved in a mixed order.
    for number in (3, 1, 5, 2, 4):
        await save(saved, verdict(Mode.SHADOW, APPROVE, REVIEW), amount=f"{number}.00", transfer_id=UUID(int=number))

    amounts = [str(row.amount) for row in (await compare(saved)).disagreements]

    assert amounts == ["5.00", "4.00", "3.00", "2.00", "1.00"]


# --- One snapshot


async def test_a_payment_saved_between_the_two_queries_is_in_neither(
    saved: asyncpg.Pool, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(postgres_comparison_reader, "READ_SECONDS", 60)
    await save(saved, verdict(Mode.SHADOW, APPROVE, REVIEW))

    async def list_waits() -> bool:
        return await saved.fetchval(
            "SELECT EXISTS (SELECT FROM pg_locks WHERE relation = 'transfer_history'::regclass AND NOT granted)")

    async with saved.acquire() as other:
        async with other.transaction():
            # Only the second query reads this table, so the comparison stops exactly between the two.
            await other.execute("LOCK TABLE transfer_history")
            comparing_now = asyncio.create_task(compare(saved))
            await eventually(list_waits)
            await save(other, verdict(Mode.SHADOW, APPROVE, BLOCK), NOW + timedelta(seconds=1))
        during = await comparing_now

    assert (during.counts.compared, len(during.disagreements)) == (1, 1)
    after = await compare(saved)
    assert (after.counts.compared, len(after.disagreements)) == (2, 2)


async def test_the_comparison_can_only_read(saved: asyncpg.Pool, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr(postgres_comparison_reader, "COUNT_DECISIONS", "DELETE FROM transfer_history")

    with pytest.raises(ComparisonUnavailable) as failure:
        await compare(saved)

    assert isinstance(failure.value.__cause__, asyncpg.ReadOnlySQLTransactionError)


# --- Time limits, and scoring that is not disturbed


@pytest.fixture
async def settings(postgres_port: int, saved: asyncpg.Pool) -> Settings:
    """Kafka does not answer here. The comparison must not need it."""
    return Settings(
        fraud_mode=Mode.SHADOW, db_host="127.0.0.1", db_port=postgres_port,
        db_name=await saved.fetchval("SELECT current_database()"), db_user="postgres", db_password=PASSWORD,
        kafka_bootstrap_servers="127.0.0.1:1")


@pytest.fixture
async def door(postgres_door: Door) -> AsyncIterator[Door]:
    await postgres_door.open()
    yield postgres_door
    # Or closing the door would wait for connections that can no longer finish.
    postgres_door.unfreeze()


async def test_a_slow_comparison_is_given_up_and_the_next_one_works(
    settings: Settings, monkeypatch: pytest.MonkeyPatch
):
    async with comparing(settings) as comparison:
        with monkeypatch.context() as patch:
            patch.setattr(postgres_comparison_reader, "COUNT_DECISIONS", SLOW_QUERY)
            async with asyncio.timeout(8):
                # More than the pool has connections, so some of them only wait for one.
                results = await asyncio.gather(*(comparison.compare() for _ in range(5)), return_exceptions=True)
        assert [type(result) for result in results] == [ComparisonUnavailable] * 5
        assert (await comparison.compare()).counts.total == 0


async def test_a_database_that_stops_answering_is_given_up_and_used_again_later(settings: Settings, door: Door):
    async with comparing(replace(settings, db_port=door.port)) as comparison:
        await comparison.compare()
        door.freeze()
        # One uses the open connection, one needs a new one, and one has to wait.
        async with asyncio.timeout(8):
            results = await asyncio.gather(*(comparison.compare() for _ in range(3)), return_exceptions=True)
        assert [type(result) for result in results] == [ComparisonUnavailable] * 3
        door.unfreeze()
        assert (await comparison.compare()).counts.total == 0


async def test_a_database_that_stops_answering_during_the_second_query_is_given_up_in_time(
    settings: Settings, saved: asyncpg.Pool, door: Door, monkeypatch: pytest.MonkeyPatch
):
    """The slowest case, because leaving the transaction waits for the database once more."""
    # The first query uses up half of the time.
    monkeypatch.setattr(
        postgres_comparison_reader, "COUNT_DECISIONS",
        f"WITH pause AS MATERIALIZED (SELECT pg_sleep(1.5)) SELECT counts.* FROM pause, ({COUNT_DECISIONS}) counts")

    async def list_waits() -> bool:
        return await saved.fetchval(
            "SELECT EXISTS (SELECT FROM pg_locks WHERE relation = 'transfer_history'::regclass AND NOT granted)")

    async with comparing(replace(settings, db_port=door.port)) as comparison, saved.acquire() as other:
        async with other.transaction():
            await other.execute("LOCK TABLE transfer_history")
            started = time.monotonic()
            hanging = asyncio.create_task(comparison.compare())
            await eventually(list_waits)
            door.freeze()
            with pytest.raises(ComparisonUnavailable):
                await hanging
            # 3 seconds for reading and 2 for leaving. The gateway waits for 10, and the login check needs some too.
            assert time.monotonic() - started < 6.5
        door.unfreeze()
        monkeypatch.undo()
        assert (await comparison.compare()).counts.total == 0


async def test_a_database_that_is_down_does_not_stop_the_start(settings: Settings, door: Door):
    await door.close()
    app = create_app(replace(settings, db_port=door.port))

    async with app.router.lifespan_context(app):
        with pytest.raises(ComparisonUnavailable):
            await app.state.comparison.compare()
        await door.open()
        comparison = await app.state.comparison.compare()

    assert (comparison.mode, comparison.counts.total) == (Mode.SHADOW, 0)


async def test_payments_are_scored_while_comparisons_hang(world: World, monkeypatch: pytest.MonkeyPatch):
    # No limit ends a comparison here, so on a slow computer they still hang when the payment is done.
    for limit in ("READ_SECONDS", "CONNECTION_SECONDS"):
        monkeypatch.setattr(postgres_comparison_reader, limit, 60)
    monkeypatch.setattr("app.main.COMPARISON_QUERY_SECONDS", 60)
    settings = replace(world.settings, fraud_mode=Mode.SHADOW)
    first, second = requested(), requested()
    async with running(settings), comparing(settings) as comparison:
        await world.send(first)
        await world.wait_for(first)
        monkeypatch.setattr(postgres_comparison_reader, "COUNT_DECISIONS", SLOW_QUERY)
        hanging = [asyncio.create_task(comparison.compare()) for _ in range(5)]

        async def slow_queries() -> bool:
            return await world.database.fetchval(
                "SELECT count(*) = 2 FROM pg_stat_activity WHERE query = $1 AND state = 'active' "
                "AND datname = current_database()", SLOW_QUERY)

        await eventually(slow_queries)
        await world.send(second)
        await world.wait_for(second)

        assert not any(task.done() for task in hanging), "the payment had to wait for the comparisons"
        stopping_at = time.monotonic()
    # Docker kills the container after 10 seconds, and stopping the consumer needs most of them.
    assert time.monotonic() - stopping_at < 5
    for task in hanging:
        task.cancel()
    await asyncio.gather(*hanging, return_exceptions=True)
