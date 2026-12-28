from typing import Protocol

from app.domain.case_summary import CaseFacts, CaseSummary


class SummaryWriter(Protocol):
    """Writes the text of a summary. It decides nothing, and gets only the facts, which name nobody."""

    async def write(self, facts: CaseFacts) -> CaseSummary: ...
