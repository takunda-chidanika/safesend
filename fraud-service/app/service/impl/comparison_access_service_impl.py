from app.domain.caller import analyst_refusal
from app.domain.errors import AccessRefused, NotLoggedIn
from app.service.refused_access_log import RefusedAccessLog
from app.service.token_checker import TokenChecker


class ComparisonAccessServiceImpl:
    def __init__(self, tokens: TokenChecker, refusals: RefusedAccessLog) -> None:
        self._tokens = tokens
        self._refusals = refusals

    async def require_analyst(self, token: str | None) -> None:
        if token is None:
            raise NotLoggedIn
        caller = await self._tokens.check(token)
        refusal = analyst_refusal(caller)
        if refusal is not None:
            await self._refusals.add_refused_comparison(caller.id, refusal)
            raise AccessRefused
