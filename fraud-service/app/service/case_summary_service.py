from typing import Protocol
from uuid import UUID

from app.domain.caller import Caller
from app.domain.case_summary import SavedSummary


class CaseSummaryService(Protocol):
    async def summarize(self, transfer_id: UUID, caller: Caller) -> SavedSummary:
        """The summary of a held payment. It is written once, and every later call gets the same one.

        Raises SummaryNotFound if the payment is unknown or was never held, and SummaryUnavailable if the database
        cannot answer in time.
        """
        ...

    async def delete_expired(self) -> None:
        """Deletes the summaries that are older than 29 days, so none gets older than 30. The audit log stays."""
        ...
