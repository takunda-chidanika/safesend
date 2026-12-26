from app.domain.errors import EventRefused
from app.domain.old_rule import decide
from app.domain.saved_decision import SavedDecision
from app.domain.transfer import ScoreRequest
from app.service.decision_store import DecisionStore
from app.service.event_publisher import EventPublisher


class ScoreTransferServiceImpl:
    def __init__(self, decisions: DecisionStore, events: EventPublisher) -> None:
        self._decisions = decisions
        self._events = events

    async def score(self, request: ScoreRequest) -> None:
        saved = await self._decisions.find(request.transfer.id)
        if saved is None:
            result = decide(request.transfer.amount)
            event = self._events.write(request, result)
            if await self._decisions.add_if_new(request, result, event):
                await self._events.publish(request.transfer, event)
                return
            # Another service saved its decision after our find(). That one counts.
            saved = await self._decisions.find(request.transfer.id)
        await self._republish(request, saved)

    async def _republish(self, request: ScoreRequest, saved: SavedDecision | None) -> None:
        if saved is None or saved.transfer != request.transfer:
            raise EventRefused("The transfer was already decided with other details")
        await self._events.publish(saved.transfer, saved.event)
        # After publishing, so that the entry is true. The first attempt may never have reached Kafka, so this can be
        # the first time that the event is published.
        await self._decisions.add_republished(request)
