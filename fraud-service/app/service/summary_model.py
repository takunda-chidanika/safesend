from typing import Protocol

from app.domain.ai_answer import ModelAnswer


class SummaryModel(Protocol):
    """An AI that writes text."""

    @property
    def name(self) -> str: ...

    async def ask(self, question: str) -> ModelAnswer:
        """Sends the question and nothing else. An expected failure is in the answer, any other one is raised."""
        ...
