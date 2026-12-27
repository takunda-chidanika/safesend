from uuid import UUID

import asyncpg

from app.domain.new_rules import NEAR_LIMIT_HIGHEST, NEAR_LIMIT_LOWEST, NEAR_LIMIT_WINDOW, VELOCITY_WINDOW
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest

# PostgreSQL keeps locks with two numbers apart from locks with one, so this never meets the lock of the migrations.
_SENDER_LOCK = 1

# The times have no upper limit on purpose: a payment that was saved earlier can carry a slightly later time, because
# the clocks of two wallets differ. The history holds only earlier payments anyway.
READ_HISTORY = """
    SELECT count(*) FILTER (WHERE final_decision = 'APPROVE') AS approved_count,
           coalesce(sum(amount) FILTER (WHERE final_decision = 'APPROVE'), 0) AS approved_total,
           coalesce(bool_or(recipient_account_id = $2) FILTER (WHERE final_decision = 'APPROVE'), false)
               AS knows_recipient,
           count(*) FILTER (WHERE requested_at > $3) AS attempts_in_10_minutes,
           count(*) FILTER (WHERE requested_at > $4 AND amount BETWEEN $5 AND $6) AS near_limit_in_24_hours
    FROM transfer_history JOIN decisions USING (transfer_id)
    WHERE sender_account_id = $1
"""


async def lock_sender(connection: asyncpg.Connection, sender_account_id: UUID) -> None:
    """Waits until no other transaction works on this sender. PostgreSQL frees the lock when the transaction ends.

    Two senders can have the same hash. Then one waits for the other for a moment, which does no harm.
    """
    await connection.execute(
        "SELECT pg_advisory_xact_lock($1, hashtext($2))", _SENDER_LOCK, str(sender_account_id))


async def read_history(connection: asyncpg.Connection, request: ScoreRequest) -> SenderHistory:
    transfer = request.transfer
    row = await connection.fetchrow(
        READ_HISTORY, transfer.sender_account_id, transfer.recipient_account_id,
        # The time of the event, not the clock. Payments that waited during an outage did not happen all at once.
        request.occurred_at - VELOCITY_WINDOW, request.occurred_at - NEAR_LIMIT_WINDOW,
        NEAR_LIMIT_LOWEST, NEAR_LIMIT_HIGHEST,
    )
    return SenderHistory(**row)
