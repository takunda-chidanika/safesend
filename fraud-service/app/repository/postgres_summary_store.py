import asyncio
import json
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from datetime import datetime, timedelta
from uuid import UUID

import asyncpg

from app.domain.ai_answer import AiCall
from app.domain.case_summary import CaseFacts, CaseSummary, HeldPayment, ReasonText, SavedSummary
from app.domain.errors import SummaryUnavailable
from app.domain.money import Money
from app.domain.transfer import ScoreRequest, Transfer
from app.enums.audit_outcome import AuditOutcome
from app.enums.decision import Decision
from app.enums.written_by import WrittenBy
from app.repository.sender_history_reader import read_past_history

# For a free connection, which includes opening one.
CONNECTION_SECONDS = 2
# For one method of the store.
STORE_SECONDS = 3


class PostgresSummaryStore:
    """Give it a pool of its own. Many summaries at once would otherwise hold the connections that scoring needs."""

    def __init__(self, database: asyncpg.Pool) -> None:
        self._database = database

    async def find(self, transfer_id: UUID) -> SavedSummary | None:
        async with self._connected() as connection:
            return await _find(connection, transfer_id)

    async def find_held_payment(self, transfer_id: UUID) -> HeldPayment | None:
        async with self._connected() as connection:
            row = await connection.fetchrow(
                """
                SELECT sender_account_id, recipient_account_id, amount, requested_at, decided_at, event
                FROM decisions JOIN transfer_history USING (transfer_id)
                WHERE transfer_id = $1 AND final_decision = $2
                """, transfer_id, Decision.REVIEW)
            if row is None:
                return None
            # The published event says which reasons really decided. In SHADOW those are not the ones in new_reasons.
            event = json.loads(row["event"])
            correlation_id = UUID(event["correlationId"])
            transfer = Transfer(
                transfer_id, row["sender_account_id"], row["recipient_account_id"], Money(row["amount"]))
            history = await read_past_history(
                connection, ScoreRequest(transfer, row["requested_at"], correlation_id), row["decided_at"])
        facts = CaseFacts(transfer.amount, event["data"]["score"], tuple(event["data"]["reasons"]), history)
        return HeldPayment(transfer_id, correlation_id, facts)

    async def add_if_new(self, new: SavedSummary, actor: UUID, correlation_id: UUID) -> SavedSummary:
        # With "read committed" each statement sees what was committed before it started. So after losing against
        # another request, the summary of that request can be read.
        async with self._connected() as connection, connection.transaction(isolation="read_committed"):
            # If another request is saving this summary, this waits for it and then returns no row.
            added = await connection.fetchval(
                """
                INSERT INTO summaries (transfer_id, written_by, what_happened, reasons, what_to_check, created_at)
                VALUES ($1, $2, $3, $4, $5, $6)
                ON CONFLICT DO NOTHING RETURNING transfer_id
                """,
                new.transfer_id, new.summary.written_by, new.summary.what_happened,
                json.dumps([[reason.code, reason.explanation] for reason in new.summary.reasons]),
                new.summary.what_to_check, new.created_at)
            if added is None:
                earlier = await _find(connection, new.transfer_id)
                if earlier is None:
                    raise SummaryUnavailable("The other summary was deleted at this moment")
                return earlier
            await connection.execute(
                """
                INSERT INTO audit_log
                    (occurred_at, actor, action, entity_type, entity_id, outcome, correlation_id)
                VALUES ($1, $2, 'WRITE_SUMMARY', 'TRANSFER', $3, $4, $5)
                """, new.created_at, str(actor), new.transfer_id, AuditOutcome.WRITTEN, correlation_id)
            return new

    async def add_call(self, call: AiCall) -> None:
        async with self._connected() as connection:
            await connection.execute(
                """
                INSERT INTO ai_calls (transfer_id, model, prompt_version, input, output, result, started_at,
                                      duration_ms, input_tokens, output_tokens)
                VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10)
                """,
                call.transfer_id, call.model, call.prompt_version, call.input, call.output, call.result,
                call.started_at, call.duration // timedelta(milliseconds=1), call.input_tokens, call.output_tokens)

    async def delete_before(self, moment: datetime) -> int:
        async with self._connected() as connection, connection.transaction():
            # Also while the AI is switched off, because there can be records from before.
            await connection.execute("DELETE FROM ai_calls WHERE started_at < $1", moment)
            # PostgreSQL answers with a text such as "DELETE 3".
            status = await connection.execute("DELETE FROM summaries WHERE created_at < $1", moment)
            return int(status.split()[-1])

    @asynccontextmanager
    async def _connected(self) -> AsyncIterator[asyncpg.Connection]:
        """A connection for one method, with a time limit. Every failure of the database becomes our own error."""
        try:
            async with (
                asyncio.timeout(STORE_SECONDS), self._database.acquire(timeout=CONNECTION_SECONDS) as connection,
            ):
                yield connection
        # A TimeoutError is an OSError too.
        except (OSError, asyncpg.PostgresError, asyncpg.InterfaceError) as error:
            raise SummaryUnavailable from error


async def _find(connection: asyncpg.Connection, transfer_id: UUID) -> SavedSummary | None:
    row = await connection.fetchrow("SELECT * FROM summaries WHERE transfer_id = $1", transfer_id)
    if row is None:
        return None
    summary = CaseSummary(
        WrittenBy(row["written_by"]), row["what_happened"],
        tuple(ReasonText(code, explanation) for code, explanation in json.loads(row["reasons"])),
        tuple(row["what_to_check"]))
    return SavedSummary(transfer_id, summary, row["created_at"])
