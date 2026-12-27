from typing import Protocol

from app.domain.comparison import Comparison


class ComparisonService(Protocol):
    async def compare(self) -> Comparison:
        """What the old and the new rules decided about every payment so far.

        Raises ComparisonUnavailable if the database cannot answer in time.
        """
        ...
