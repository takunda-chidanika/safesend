from app.domain.caller import Caller, internal_refusal
from app.domain.errors import AccessRefused, NotLoggedIn
from app.service.refused_access_log import RefusedAccessLog
from app.service.token_checker import TokenChecker


class SummaryAccessServiceImpl:
    def __init__(self, tokens: TokenChecker, refusals: RefusedAccessLog) -> None:
        self._tokens = tokens
        self._refusals = refusals

    async def require_internal(self, token: str | None) -> Caller:
        if token is None:
            raise NotLoggedIn
        caller = await self._tokens.check(token)
        refusal = internal_refusal(caller)
        if refusal is not None:
            await self._refusals.add_refused_summary(caller.id, refusal)
            raise AccessRefused
        return caller
