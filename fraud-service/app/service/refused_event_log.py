from typing import Protocol

from app.domain.refused_event import RefusedEvent


class RefusedEventLog(Protocol):
    async def add_if_new(self, event: RefusedEvent) -> None:
        """Records in the audit log that the event was refused. Only the first call for a position adds an entry."""
        ...
