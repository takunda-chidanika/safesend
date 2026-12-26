from dataclasses import dataclass
from datetime import datetime
from uuid import UUID

from app.domain.money import Money


@dataclass(frozen=True)
class Transfer:
    """Two transfers are equal when every field is. That is how a repeat with other details is found."""

    id: UUID
    sender_account_id: UUID
    recipient_account_id: UUID
    amount: Money

    def __post_init__(self) -> None:
        if self.sender_account_id == self.recipient_account_id:
            raise ValueError("The sender and the recipient are the same account")


@dataclass(frozen=True)
class ScoreRequest:
    """The wallet's request to decide about one transfer."""

    transfer: Transfer
    occurred_at: datetime
    correlation_id: UUID
