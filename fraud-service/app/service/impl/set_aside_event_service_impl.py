from app.domain.refused_event import RefusedEvent
from app.service.dead_letter_publisher import DeadLetterPublisher
from app.service.refused_event_log import RefusedEventLog


class SetAsideEventServiceImpl:
    def __init__(self, refusals: RefusedEventLog, dead_letters: DeadLetterPublisher) -> None:
        self._refusals = refusals
        self._dead_letters = dead_letters

    async def set_aside(self, event: RefusedEvent) -> None:
        # The entry comes first, so no event is ever set aside without one. If the copy then fails, the event is tried
        # again: that adds no second entry, and at worst a second copy.
        await self._refusals.add_if_new(event)
        await self._dead_letters.publish(event)
