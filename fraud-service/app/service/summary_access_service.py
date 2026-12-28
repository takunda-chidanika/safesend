from typing import Protocol

from app.domain.caller import Caller


class SummaryAccessService(Protocol):
    async def require_internal(self, token: str | None) -> Caller:
        """Returns the caller only if it is one of our own services, and not also a customer or an analyst.

        Raises the same errors as ComparisonAccessService, and records a wrong role in the same way.
        """
        ...
