import asyncio
from uuid import UUID

from app.domain.caller import Caller
from app.domain.case_summary import SavedSummary
from app.service.ai_call_log import AiCallLog
from app.service.case_summary_service import CaseSummaryService
from app.service.impl.ai_summary_writer import AiSummaryWriter
from app.service.impl.case_summary_service_impl import CaseSummaryServiceImpl
from app.service.summary_model import SummaryModel
from app.service.summary_store import SummaryStore

# From the start of the request to the end of the call, with the wait for the turn and one repeat. Afterwards there are
# only two short steps in the database. The case service waits 25 seconds for the answer. If a slow database makes it
# later than that, the summary is still saved, and the case service gets it when it asks again.
AI_SECONDS = 20
# With less time left there is no call, because it would probably be paid for and then cut off.
MIN_CALL_SECONDS = 5


class AiCaseSummaryServiceImpl:
    """Lets the AI write the summaries, one after the other. If the turn does not come in time, the plain one is used.

    The turn lasts until the summary is saved. So the next request for the same payment finds it, and one payment leads
    to one call. A second copy of this service has turns of its own, so there can be a second call then. But PostgreSQL
    still lets only one summary in.
    """

    def __init__(
        self, summaries: SummaryStore, calls: AiCallLog, model: SummaryModel, plain: CaseSummaryService
    ) -> None:
        self._summaries = summaries
        self._calls = calls
        self._model = model
        self._plain = plain
        self._turn = asyncio.Lock()

    async def summarize(self, transfer_id: UUID, caller: Caller) -> SavedSummary:
        until = asyncio.get_running_loop().time() + AI_SECONDS
        start_by = until - MIN_CALL_SECONDS
        # A saved summary does not wait for the turn.
        saved = await self._summaries.find(transfer_id)
        if saved is not None:
            return saved
        try:
            async with asyncio.timeout_at(start_by):
                await self._turn.acquire()
        except TimeoutError:
            return await self._plain.summarize(transfer_id, caller)
        try:
            writer = AiSummaryWriter(self._model, self._calls, transfer_id, start_by, until)
            # It first looks again whether there is a summary, because another request may have had the turn before.
            return await CaseSummaryServiceImpl(self._summaries, writer).summarize(transfer_id, caller)
        finally:
            self._turn.release()

    async def delete_expired(self) -> None:
        await self._plain.delete_expired()
