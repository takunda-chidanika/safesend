from dataclasses import dataclass

from app.domain.transfer import Transfer


@dataclass(frozen=True)
class SavedDecision:
    transfer: Transfer
    # The exact text that is published, first time and every repeat.
    event: str
