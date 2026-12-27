from typing import Protocol

from app.domain.comparison import DecisionCounts, Disagreement


class ComparisonReader(Protocol):
    async def read(self, limit: int) -> tuple[DecisionCounts, tuple[Disagreement, ...]]:
        """The numbers and the newest disagreements, at most as many as the limit. Both show the same moment.

        Raises ComparisonUnavailable if the database cannot answer in time.
        """
        ...
