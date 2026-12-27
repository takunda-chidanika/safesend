import asyncio
from datetime import UTC, datetime
from uuid import UUID, uuid4

import asyncpg

from app.domain.errors import RefusalNotRecorded
from app.enums.access_refusal import AccessRefusal
from app.enums.audit_outcome import AuditOutcome

# For a free connection and the entry together.
RECORD_SECONDS = 2


class PostgresRefusedAccessLog:
    """Give it the pool of the comparison, never the one of scoring. Anyone with a login can cause refusals."""

    def __init__(self, database: asyncpg.Pool) -> None:
        self._database = database

    async def add_refused_comparison(self, user_id: UUID, reason: AccessRefusal) -> None:
        try:
            async with asyncio.timeout(RECORD_SECONDS), self._database.acquire(timeout=RECORD_SECONDS) as connection:
                await connection.execute(
                    """
                    INSERT INTO audit_log
                        (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id)
                    VALUES ($1, $2, 'READ_COMPARISON', 'USER', $3, $4, $5, $6)
                    """,
                    datetime.now(UTC), str(user_id), user_id, AuditOutcome.REFUSED, reason, uuid4(),
                )
        # A TimeoutError is an OSError too.
        except (OSError, asyncpg.PostgresError, asyncpg.InterfaceError) as error:
            raise RefusalNotRecorded from error
