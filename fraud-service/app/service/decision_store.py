from collections.abc import Callable
from typing import Protocol
from uuid import UUID

from app.domain.saved_decision import SavedDecision
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest
from app.domain.verdict import Verdict


class DecisionStore(Protocol):
    async def find(self, transfer_id: UUID) -> SavedDecision | None: ...

    async def add_if_new(self, request: ScoreRequest, verdict: Verdict, event: str) -> bool:
        """Saves the decision, the history and the audit entry together. False if the transfer has a decision."""
        ...

    async def add_if_new_from_history(
        self, request: ScoreRequest, decide: Callable[[SenderHistory], tuple[Verdict, str]]
    ) -> str | None:
        """Reads the sender's history, asks decide() for the verdict and the event, and saves them.

        All of it is one transaction, and only one per sender at a time. Otherwise two services could both miss the
        sixth payment. Returns the event, or None if the transfer has a decision.
        """
        ...

    async def add_republished(self, request: ScoreRequest) -> None:
        """Records in the audit log that a saved decision was published on a later attempt.

        The first attempt may not have reached Kafka.
        """
        ...
