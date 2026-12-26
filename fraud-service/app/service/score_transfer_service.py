from typing import Protocol

from app.domain.transfer import ScoreRequest


class ScoreTransferService(Protocol):
    """A Protocol is Python's interface. A class fits if it has these methods. It need not inherit."""

    async def score(self, request: ScoreRequest) -> None:
        """Decides once per transfer. Commit the Kafka offset only after this has returned."""
        ...
