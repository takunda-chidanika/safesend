import asyncio

import asyncpg

from app.domain.comparison import DecisionCounts, Disagreement
from app.domain.errors import ComparisonUnavailable
from app.domain.money import Money
from app.enums.decision import Decision
from app.enums.mode import Mode

# For a free connection, which includes opening one.
CONNECTION_SECONDS = 2
# For everything together. If PostgreSQL stops answering, giving up takes a little longer: leaving the transaction waits
# for it once more, for at most the pool's limit for one query. So 5 seconds in all, and the gateway waits for 10.
READ_SECONDS = 3

COUNT_DECISIONS = """
    SELECT old_decision, new_decision, new_failed, count(*) AS payments
    FROM decisions
    GROUP BY old_decision, new_decision, new_failed
"""
# new_decision is NULL if there is nothing to compare, and then "<>" is not true. The index of migration 004 has the
# same condition and the same order. transfer_id only decides between two payments of the same moment.
NEWEST_DISAGREEMENTS = """
    SELECT decided_at, amount, mode, old_decision, new_decision, new_score, new_reasons, final_decision
    FROM decisions JOIN transfer_history USING (transfer_id)
    WHERE old_decision <> new_decision
    ORDER BY decided_at DESC, transfer_id DESC
    LIMIT $1
"""


class PostgresComparisonReader:
    """Give it a pool of its own. A slow comparison would otherwise hold a connection that scoring needs."""

    def __init__(self, database: asyncpg.Pool) -> None:
        self._database = database

    async def read(self, limit: int) -> tuple[DecisionCounts, tuple[Disagreement, ...]]:
        try:
            # With "repeatable read" both queries see the moment of the first one. Otherwise a payment saved between
            # them would be in the list, but not in the numbers.
            async with (
                asyncio.timeout(READ_SECONDS),
                self._database.acquire(timeout=CONNECTION_SECONDS) as connection,
                connection.transaction(isolation="repeatable_read", readonly=True),
            ):
                groups = await connection.fetch(COUNT_DECISIONS)
                newest = await connection.fetch(NEWEST_DISAGREEMENTS, limit)
        # A TimeoutError is an OSError too.
        except (OSError, asyncpg.PostgresError, asyncpg.InterfaceError) as error:
            raise ComparisonUnavailable("The comparison could not be read") from error
        return _counts(groups), tuple(_disagreement(row) for row in newest)


def _counts(groups: list[asyncpg.Record]) -> DecisionCounts:
    without_new = [row for row in groups if row["new_decision"] is None]
    return DecisionCounts(
        only_old_rule=sum(row["payments"] for row in without_new if not row["new_failed"]),
        new_rules_failed=sum(row["payments"] for row in without_new if row["new_failed"]),
        by_pair={(Decision(row["old_decision"]), Decision(row["new_decision"])): row["payments"]
                 for row in groups if row["new_decision"] is not None},
    )


def _disagreement(row: asyncpg.Record) -> Disagreement:
    return Disagreement(
        decided_at=row["decided_at"], amount=Money(row["amount"]), mode=Mode(row["mode"]),
        old_decision=Decision(row["old_decision"]), new_decision=Decision(row["new_decision"]),
        new_score=row["new_score"], new_reasons=tuple(row["new_reasons"]),
        final_decision=Decision(row["final_decision"]),
    )
