from typing import Protocol

from app.domain.refused_event import RefusedEvent


class DeadLetterPublisher(Protocol):
    async def publish(self, event: RefusedEvent) -> None:
        """Copies the event to the dead letter topic. Returns only after Kafka has confirmed the copy."""
        ...
