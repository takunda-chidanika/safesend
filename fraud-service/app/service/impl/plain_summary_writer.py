from app.domain.case_summary import CaseFacts, CaseSummary, plain_summary


class PlainSummaryWriter:
    """Needs nothing from outside, so it always works."""

    async def write(self, facts: CaseFacts) -> CaseSummary:
        return plain_summary(facts)
