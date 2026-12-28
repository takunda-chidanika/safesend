from typing import Protocol

from app.domain.ai_answer import AiCall


class AiCallLog(Protocol):
    async def add_call(self, call: AiCall) -> None:
        """Saves the record. Raises SummaryUnavailable if the database cannot do it in time."""
        ...
