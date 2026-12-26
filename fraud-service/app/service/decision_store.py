from typing import Protocol
from uuid import UUID

from app.domain.old_rule import RuleResult
from app.domain.saved_decision import SavedDecision
from app.domain.transfer import ScoreRequest


class DecisionStore(Protocol):
    async def find(self, transfer_id: UUID) -> SavedDecision | None: ...

    async def add_if_new(self, request: ScoreRequest, result: RuleResult, event: str) -> bool:
        """Saves the decision, the history and the audit entry together. False if the transfer has a decision."""
        ...

    async def add_republished(self, request: ScoreRequest) -> None:
        """Records in the audit log that a saved decision was published on a later attempt.

        The first attempt may not have reached Kafka.
        """
        ...
