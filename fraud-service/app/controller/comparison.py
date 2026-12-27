from typing import Annotated

from fastapi import APIRouter, Depends, Request
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer

from app.dto.comparison_response import ComparisonResponse
from app.dto.problem import Problem

router = APIRouter()

# Only takes the token out of its header. auto_error=False leaves the answer without one to us.
_bearer = HTTPBearer(scheme_name="token", bearerFormat="JWT", auto_error=False)
_ERRORS = {
    401: "No valid access token", 403: "Not an analyst, or also a customer", 500: "Unexpected error",
    503: "The login or the comparison cannot be checked right now",
}


async def only_analysts(
    request: Request, credentials: Annotated[HTTPAuthorizationCredentials | None, Depends(_bearer)]
) -> None:
    await request.app.state.access.require_analyst(credentials.credentials if credentials else None)


@router.get(
    "/api/fraud/comparison", dependencies=[Depends(only_analysts)],
    responses={status: {"model": Problem, "description": text} for status, text in _ERRORS.items()})
async def comparison(request: Request) -> ComparisonResponse:
    """How often the old and the new fraud rules agree, and the newest payments where they differ."""
    return ComparisonResponse.of(await request.app.state.comparison.compare())
