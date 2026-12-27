from typing import Protocol


class ComparisonAccessService(Protocol):
    async def require_analyst(self, token: str | None) -> None:
        """Returns only if the token belongs to an analyst who is not also a customer.

        Raises NotLoggedIn, TokenRefused or TokenCheckUnavailable. For a wrong role it first records the refusal, then
        raises AccessRefused. If the refusal cannot be recorded, it raises RefusalNotRecorded instead.
        """
        ...
