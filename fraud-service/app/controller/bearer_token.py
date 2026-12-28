from typing import Annotated

from fastapi import Depends
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

# Only takes the token out of its header. auto_error=False leaves the answer without one to us.
_bearer = HTTPBearer(scheme_name="token", bearerFormat="JWT", auto_error=False)


async def bearer_token(credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(_bearer)]) -> str | None:
    return credentials.credentials if credentials else None
