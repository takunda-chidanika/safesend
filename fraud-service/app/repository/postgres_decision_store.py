from collections.abc import Callable
from datetime import UTC, datetime
from uuid import UUID

import asyncpg

from app.domain.money import Money
from app.domain.saved_decision import SavedDecision
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.enums.audit_outcome import AuditOutcome
from app.repository.sender_history_reader import lock_sender, read_history


class PostgresDecisionStore:
    def __init__(self, database: asyncpg.Pool) -> None:
        self._database = database

    async def find(self, transfer_id: UUID) -> SavedDecision | None:
        row = await self._database.fetchrow(
            """
            SELECT transfer_id, sender_account_id, recipient_account_id, amount, event
            FROM decisions JOIN transfer_history USING (transfer_id)
            WHERE transfer_id = $1
            """,
            transfer_id,
        )
        if row is None:
            return None
        transfer = Transfer(
            row["transfer_id"], row["sender_account_id"], row["recipient_account_id"], Money(row["amount"]))
        return SavedDecision(transfer, row["event"])

    async def add_if_new(self, request: ScoreRequest, verdict: Verdict, event: str) -> bool:
        async with self._database.acquire() as connection, connection.transaction():
            return await _add_if_new(connection, request, verdict, event)

    async def add_if_new_from_history(
        self, request: ScoreRequest, decide: Callable[[SenderHistory], tuple[Verdict, str]]
    ) -> str | None:
        # With "read committed" each statement sees what was committed before it started. So the history, read after
        # the lock, includes the payment of the service that held the lock before. A stricter level would not see it.
        async with (
            self._database.acquire() as connection,
            connection.transaction(isolation="read_committed"),
        ):
            await lock_sender(connection, request.transfer.sender_account_id)
            verdict, event = decide(await read_history(connection, request))
            return event if await _add_if_new(connection, request, verdict, event) else None

    async def add_republished(self, request: ScoreRequest) -> None:
        async with self._database.acquire() as connection:
            await _add_audit_entry(connection, request, AuditOutcome.REPUBLISHED, ())


async def _add_if_new(connection: asyncpg.Connection, request: ScoreRequest, verdict: Verdict, event: str) -> bool:
    """Three rows or none. It must run inside a transaction."""
    transfer, final, new = request.transfer, verdict.final, verdict.new
    # If another service is saving this transfer, this waits for it and then returns no row.
    added = await connection.fetchval(
        """
        INSERT INTO decisions
            (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at,
             new_decision, new_score, new_reasons, new_failed)
        VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11)
        ON CONFLICT DO NOTHING RETURNING transfer_id
        """,
        transfer.id, verdict.old.decision, final.decision, verdict.decided_by, verdict.mode, event, datetime.now(UTC),
        new and new.decision, new and new.score, new and new.reasons, verdict.new_failed,
    )
    if added is None:
        return False
    await connection.execute(
        """
        INSERT INTO transfer_history
            (transfer_id, sender_account_id, recipient_account_id, amount, requested_at)
        VALUES ($1, $2, $3, $4, $5)
        """,
        transfer.id, transfer.sender_account_id, transfer.recipient_account_id, transfer.amount.amount,
        request.occurred_at,
    )
    await _add_audit_entry(connection, request, AuditOutcome(final.decision), final.reasons)
    return True


async def _add_audit_entry(
    connection: asyncpg.Connection, request: ScoreRequest, outcome: AuditOutcome, reasons: tuple[str, ...]
) -> None:
    await connection.execute(
        """
        INSERT INTO audit_log
            (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id)
        VALUES ($1, 'fraud-service', 'SCORE_TRANSFER', 'TRANSFER', $2, $3, $4, $5)
        """,
        # No reason is NULL, not an empty text.
        datetime.now(UTC), request.transfer.id, outcome, ",".join(reasons) or None, request.correlation_id,
    )
