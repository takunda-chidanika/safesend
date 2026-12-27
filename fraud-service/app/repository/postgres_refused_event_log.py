from datetime import UTC, datetime

import asyncpg

from app.domain.refused_event import RefusedEvent
from app.enums.audit_outcome import AuditOutcome


class PostgresRefusedEventLog:
    def __init__(self, database: asyncpg.Pool) -> None:
        self._database = database

    async def add_if_new(self, event: RefusedEvent) -> None:
        # event_position is unique, so PostgreSQL itself refuses a second entry, also from another service.
        await self._database.execute(
            """
            INSERT INTO audit_log
                (occurred_at, actor, action, entity_type, entity_id, outcome, reason_code, correlation_id,
                 event_position)
            VALUES ($1, 'fraud-service', 'READ_EVENT', 'EVENT', $2, $3, $4, $5, $6)
            ON CONFLICT (event_position) DO NOTHING
            """,
            datetime.now(UTC), event.id, AuditOutcome.REFUSED, event.reason, event.correlation_id or event.id,
            event.position,
        )
