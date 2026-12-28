from datetime import datetime
from typing import Protocol
from uuid import UUID

from app.domain.case_summary import HeldPayment, SavedSummary


class SummaryStore(Protocol):
    """Every method raises SummaryUnavailable if the database cannot do it in time."""

    async def find(self, transfer_id: UUID) -> SavedSummary | None: ...

    async def find_held_payment(self, transfer_id: UUID) -> HeldPayment | None:
        """None if the payment is unknown or was never held for review."""
        ...

    async def add_if_new(self, new: SavedSummary, actor: UUID, correlation_id: UUID) -> SavedSummary:
        """Saves the summary and its audit entry together. Returns the one that counts, which can be an earlier one."""
        ...

    async def delete_before(self, moment: datetime) -> int:
        """Deletes older summaries and records of the AI. Returns how many summaries. The audit log stays."""
        ...
