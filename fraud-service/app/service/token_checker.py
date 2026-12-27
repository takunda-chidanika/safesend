from typing import Protocol

from app.domain.caller import Caller


class TokenChecker(Protocol):
    async def check(self, token: str) -> Caller:
        """Raises TokenRefused if the token is not valid, and TokenCheckUnavailable if nobody can say."""
        ...
