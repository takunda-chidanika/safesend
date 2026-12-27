import asyncio
import logging

from app.domain import new_rules, old_rule
from app.domain.errors import EventRefused
from app.domain.old_rule import RuleResult
from app.domain.saved_decision import SavedDecision
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest
from app.domain.verdict import Verdict
from app.enums.mode import Mode
from app.enums.refusal_reason import RefusalReason
from app.service.decision_store import DecisionStore
from app.service.event_publisher import EventPublisher

# In SHADOW a payment waits at most this long for the new rules, before the old rule decides without them.
SHADOW_SECONDS = 3

log = logging.getLogger(__name__)


class ScoreTransferServiceImpl:
    def __init__(self, decisions: DecisionStore, events: EventPublisher, mode: Mode) -> None:
        self._decisions = decisions
        self._events = events
        self._mode = mode

    async def score(self, request: ScoreRequest) -> None:
        saved = await self._decisions.find(request.transfer.id)
        if saved is None:
            event = await self._decide_and_save(request)
            if event is not None:
                await self._events.publish(request.transfer, event)
                return
            # Another service saved its decision after our find(). That one counts.
            saved = await self._decisions.find(request.transfer.id)
            if saved is None:
                # The database contradicts itself. That says nothing about the event, so it must not be set aside.
                raise RuntimeError("The transfer has a decision, but it was not found")
        await self._republish(request, saved)

    async def _decide_and_save(self, request: ScoreRequest) -> str | None:
        """The event to publish, or None if the transfer already has a decision."""
        old = old_rule.decide(request.transfer.amount)
        match self._mode:
            case Mode.LEGACY:
                return await self._save_old_result(request, old)
            case Mode.SHADOW:
                return await self._save_in_shadow(request, old)
            case Mode.LIVE:
                # A failure is raised, and the event is tried again. There is no other decision to use.
                return await self._save_both_results(request, old)

    async def _save_in_shadow(self, request: ScoreRequest, old: RuleResult) -> str | None:
        try:
            async with asyncio.timeout(SHADOW_SECONDS):
                return await self._save_both_results(request, old)
        except Exception as error:
            # Only the kind of error, because its text could repeat the event.
            log.warning("The new rules gave no result, so only the old one is saved: %s", type(error).__name__)
        # The failed transaction is gone, so this starts a clean one that does not need the new rules at all.
        return await self._save_old_result(request, old)

    async def _save_old_result(self, request: ScoreRequest, old: RuleResult) -> str | None:
        verdict = Verdict(self._mode, old)
        event = self._events.write(request, verdict)
        return event if await self._decisions.add_if_new(request, verdict, event) else None

    async def _save_both_results(self, request: ScoreRequest, old: RuleResult) -> str | None:
        def decide(history: SenderHistory) -> tuple[Verdict, str]:
            verdict = Verdict(self._mode, old, new_rules.score(request.transfer, history))
            return verdict, self._events.write(request, verdict)

        return await self._decisions.add_if_new_from_history(request, decide)

    async def _republish(self, request: ScoreRequest, saved: SavedDecision) -> None:
        if saved.transfer != request.transfer:
            raise EventRefused(
                RefusalReason.DETAILS_DO_NOT_MATCH, "The transfer was already decided with other details")
        await self._events.publish(saved.transfer, saved.event)
        # After publishing, so that the entry is true. The first attempt may never have reached Kafka, so this can be
        # the first time that the event is published.
        await self._decisions.add_republished(request)
