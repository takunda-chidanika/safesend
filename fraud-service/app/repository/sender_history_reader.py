from datetime import UTC, datetime, timedelta
from decimal import Decimal
from uuid import UUID

import asyncpg

from app.domain.new_rules import (
    CLOCK_DIFFERENCE, NEAR_LIMIT_HIGHEST, NEAR_LIMIT_LOWEST, NEAR_LIMIT_WINDOW, VELOCITY_WINDOW,
)
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest

# PostgreSQL keeps locks with two numbers apart from locks with one, so this never meets the lock of the migrations.
_SENDER_LOCK = 1

# Both windows end 5 minutes after the event ($5), not at the event: a payment that was saved earlier can carry a
# slightly later time, because the clocks of two wallets differ. Without an end, a payment dated far in the future
# would count in every window until that date.
READ_HISTORY = """
    SELECT count(*) FILTER (WHERE final_decision = 'APPROVE') AS approved_count,
           coalesce(sum(amount) FILTER (WHERE final_decision = 'APPROVE'), 0) AS approved_total,
           coalesce(bool_or(recipient_account_id = $2) FILTER (WHERE final_decision = 'APPROVE'), false)
               AS knows_recipient,
           count(*) FILTER (WHERE requested_at > $3 AND requested_at <= $5) AS attempts_in_10_minutes,
           count(*) FILTER (WHERE requested_at > $4 AND requested_at <= $5 AND amount BETWEEN $6 AND $7)
               AS near_limit_in_24_hours
    FROM transfer_history JOIN decisions USING (transfer_id)
    WHERE sender_account_id = $1
"""
# The same history for a payment of the past: only what was decided before it ($8). The time of the event would be wrong
# here, because events can arrive late.
# This is what scoring saw as long as payments are saved in the order of decided_at. That is not so if the clock is set
# back, if the old rule saves a payment without the lock at the same moment, or for the demo payments of
# infra/seed/rules-fraud.sql, which are added later with dates in the past. Only the text of a summary can then be a
# little wrong, never a decision.
READ_PAST_HISTORY = READ_HISTORY + "AND decided_at < $8"


async def lock_sender(connection: asyncpg.Connection, sender_account_id: UUID) -> None:
    """Waits until no other transaction works on this sender. PostgreSQL frees the lock when the transaction ends.

    Two senders can have the same hash. Then one waits for the other for a moment, which does no harm.
    """
    await connection.execute(
        "SELECT pg_advisory_xact_lock($1, hashtext($2))", _SENDER_LOCK, str(sender_account_id))


async def read_history(connection: asyncpg.Connection, request: ScoreRequest) -> SenderHistory:
    return SenderHistory(**await connection.fetchrow(READ_HISTORY, *_parameters(request)))


async def read_past_history(
    connection: asyncpg.Connection, request: ScoreRequest, decided_at: datetime
) -> SenderHistory:
    """The history as it was when this payment was decided. Later payments are not in it."""
    return SenderHistory(**await connection.fetchrow(READ_PAST_HISTORY, *_parameters(request), decided_at))


def _parameters(request: ScoreRequest) -> tuple[UUID | datetime | Decimal, ...]:
    transfer = request.transfer
    return (
        transfer.sender_account_id, transfer.recipient_account_id,
        # The time of the event, not the clock. Payments that waited during an outage did not happen all at once.
        _move(request.occurred_at, -VELOCITY_WINDOW), _move(request.occurred_at, -NEAR_LIMIT_WINDOW),
        _move(request.occurred_at, CLOCK_DIFFERENCE), NEAR_LIMIT_LOWEST, NEAR_LIMIT_HIGHEST,
    )


def _move(time: datetime, by: timedelta) -> datetime:
    """time + by, but never outside the years 1 to 9999. The contract accepts those years, and Python has no others."""
    try:
        return time + by
    except OverflowError:
        return (datetime.min if by < timedelta() else datetime.max).replace(tzinfo=UTC)
