from app.domain.comparison import Comparison
from app.enums.mode import Mode
from app.service.comparison_reader import ComparisonReader

SHOWN_DISAGREEMENTS = 100


class ComparisonServiceImpl:
    def __init__(self, decisions: ComparisonReader, mode: Mode) -> None:
        self._decisions = decisions
        self._mode = mode

    async def compare(self) -> Comparison:
        # One more than is shown. If it comes back, there are others.
        counts, newest = await self._decisions.read(SHOWN_DISAGREEMENTS + 1)
        return Comparison(self._mode, counts, newest[:SHOWN_DISAGREEMENTS], len(newest) > SHOWN_DISAGREEMENTS)
