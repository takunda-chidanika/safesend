from datetime import UTC, datetime
from uuid import UUID

import asyncpg

from app.domain.money import Money
from app.domain.old_rule import RuleResult
from app.domain.saved_decision import SavedDecision
from app.domain.transfer import ScoreRequest, Transfer
from app.enums.audit_outcome import AuditOutcome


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

    async def add_if_new(self, request: ScoreRequest, result: RuleResult, event: str) -> bool:
        transfer = request.transfer
        async with self._database.acquire() as connection, connection.transaction():
            # If another service is saving this transfer, this waits for it and then returns no row.
            added = await connection.fetchval(
                """
                INSERT INTO decisions
                    (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at)
                VALUES ($1, $2, $2, 'OLD', 'LEGACY', $3, $4)
                ON CONFLICT DO NOTHING RETURNING transfer_id
                """,
                transfer.id, result.decision, event, datetime.now(UTC),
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
            reason = result.reasons[0] if result.reasons else None
            await _add_audit_entry(connection, request, AuditOutcome(result.decision), reason)
        return True

    async def add_republished(self, request: ScoreRequest) -> None:
        async with self._database.acquire() as connection:
            await _add_audit_entry(connection, request, AuditOutcome.REPUBLISHED, None)


async def _add_audit_entry(
    connection: asyncpg.Connection, request: ScoreRequest, outcome: AuditOutcome, reason: str | None
) -> None:
    await connection.execute(
        """
        INSERT INTO audit_log
            (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id)
        VALUES ($1, 'fraud-service', 'SCORE_TRANSFER', 'TRANSFER', $2, $3, $4, $5)
        """,
        datetime.now(UTC), request.transfer.id, outcome, reason, request.correlation_id,
    )
