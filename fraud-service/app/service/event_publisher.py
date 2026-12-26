from typing import Protocol

from app.domain.old_rule import RuleResult
from app.domain.transfer import ScoreRequest, Transfer


class EventPublisher(Protocol):
    def write(self, request: ScoreRequest, result: RuleResult) -> str:
        """The text of a new event. It is saved before it is published."""
        ...

    async def publish(self, transfer: Transfer, event: str) -> None:
        """Returns only after Kafka has confirmed the event."""
        ...
