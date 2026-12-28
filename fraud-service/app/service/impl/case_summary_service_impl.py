import logging
from datetime import UTC, datetime
from uuid import UUID

from app.domain.caller import Caller
from app.domain.case_summary import KEEP, SavedSummary
from app.domain.errors import SummaryNotFound
from app.service.summary_store import SummaryStore
from app.service.summary_writer import SummaryWriter

log = logging.getLogger(__name__)


class CaseSummaryServiceImpl:
    def __init__(self, summaries: SummaryStore, writer: SummaryWriter) -> None:
        self._summaries = summaries
        self._writer = writer

    async def summarize(self, transfer_id: UUID, caller: Caller) -> SavedSummary:
        saved = await self._summaries.find(transfer_id)
        if saved is not None:
            return saved
        payment = await self._summaries.find_held_payment(transfer_id)
        if payment is None:
            raise SummaryNotFound
        summary = await self._writer.write(payment.facts)
        # Another request may have saved one since find(). Then this returns that one, so both get the same answer.
        return await self._summaries.add_if_new(
            SavedSummary(transfer_id, summary, datetime.now(UTC)), caller.id, payment.correlation_id)

    async def delete_expired(self) -> None:
        deleted = await self._summaries.delete_before(datetime.now(UTC) - KEEP)
        log.info("Deleted %s summaries that were older than %s days", deleted, KEEP.days)
