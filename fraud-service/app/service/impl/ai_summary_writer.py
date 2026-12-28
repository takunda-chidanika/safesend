import asyncio
import logging
import time
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from uuid import UUID

from app.domain.ai_answer import MAX_OUTPUT, AiCall, AnswerRefused, ModelAnswer, read_answer
from app.domain.ai_prompt import PROMPT_VERSION, prompt_input
from app.domain.case_summary import CaseFacts, CaseSummary, plain_summary
from app.domain.errors import SummaryUnavailable
from app.enums.ai_result import AiResult
from app.service.ai_call_log import AiCallLog
from app.service.summary_model import SummaryModel

log = logging.getLogger(__name__)


@dataclass(frozen=True)
class CheckedAnswer:
    answer: ModelAnswer
    result: AiResult
    # None if the text may not be used.
    summary: CaseSummary | None


async def ask_and_check(model: SummaryModel, facts: CaseFacts, until: float) -> CheckedAnswer:
    """Asks the AI and checks its answer. evaluation/ uses it too, so it tests what really runs.

    "until" is a time of the event loop's clock.
    """
    try:
        async with asyncio.timeout_at(until):
            answer = await model.ask(prompt_input(facts))
        if answer.problem is not None:
            return CheckedAnswer(answer, answer.problem, None)
        return CheckedAnswer(answer, AiResult.USED, read_answer(answer.text, facts))
    except AnswerRefused as refused:
        return CheckedAnswer(answer, refused.result, None)
    except TimeoutError:
        return CheckedAnswer(ModelAnswer(AiResult.TOO_SLOW), AiResult.TOO_SLOW, None)
    except Exception as error:
        # The kind only, because the text of a library's error can repeat what was sent, or the key.
        log.error("Unexpected error while asking the AI: %s", type(error).__name__)
        return CheckedAnswer(ModelAnswer(AiResult.PROVIDER_ERROR), AiResult.PROVIDER_ERROR, None)


class AiSummaryWriter:
    """Writes the summary of one payment with the AI, or the plain one after any problem.

    There is one object per payment, because the record needs the payment's ID. The AI never gets it.
    """

    def __init__(
        self, model: SummaryModel, calls: AiCallLog, transfer_id: UUID, start_by: float, until: float
    ) -> None:
        self._model = model
        self._calls = calls
        self._transfer_id = transfer_id
        # Both are times of the event loop's clock.
        self._start_by = start_by
        self._until = until

    async def write(self, facts: CaseFacts) -> CaseSummary:
        # Directly before the call, because the database can have been slow since the request got its turn.
        if asyncio.get_running_loop().time() > self._start_by:
            log.warning("There is no time left to ask the AI, so the plain summary is used")
            return plain_summary(facts)
        started_at, started = datetime.now(UTC), time.monotonic()
        checked = await ask_and_check(self._model, facts, self._until)
        duration = timedelta(seconds=time.monotonic() - started)
        if checked.summary is None:
            log.warning("The plain summary is used instead of the AI: %s", checked.result)
        call = AiCall(
            self._transfer_id, self._model.name, PROMPT_VERSION, prompt_input(facts), _storable(checked.answer.text),
            checked.result, started_at, duration, checked.answer.input_tokens, checked.answer.output_tokens)
        try:
            await self._calls.add_call(call)
        except SummaryUnavailable:
            log.error("The call to the AI could not be recorded, so its text is not used")
            return plain_summary(facts)
        return checked.summary or plain_summary(facts)


def _storable(text: str) -> str:
    # PostgreSQL has no NUL character, and UTF-8 no half of a character pair.
    return text[:MAX_OUTPUT].replace("\0", "?").encode("utf-8", "replace").decode()
