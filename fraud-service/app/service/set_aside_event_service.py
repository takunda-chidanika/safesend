from typing import Protocol

from app.domain.refused_event import RefusedEvent


class SetAsideEventService(Protocol):
    async def set_aside(self, event: RefusedEvent) -> None:
        """Records and copies a bad event. Commit the Kafka offset only after this has returned."""
        ...
