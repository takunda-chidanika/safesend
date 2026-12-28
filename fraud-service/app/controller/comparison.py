from typing import Annotated

from fastapi import APIRouter, Depends, Request

from app.controller.bearer_token import bearer_token
from app.dto.comparison_response import ComparisonResponse
from app.dto.problem import Problem

router = APIRouter()

_ERRORS = {
    401: "No valid access token", 403: "Not an analyst, or also a customer", 500: "Unexpected error",
    503: "The login or the comparison cannot be checked right now",
}


async def only_analysts(request: Request, token: Annotated[str | None, Depends(bearer_token)]) -> None:
    await request.app.state.access.require_analyst(token)


@router.get(
    "/api/fraud/comparison", dependencies=[Depends(only_analysts)],
    responses={status: {"model": Problem, "description": text} for status, text in _ERRORS.items()})
async def comparison(request: Request) -> ComparisonResponse:
    """How often the old and the new fraud rules agree, and the newest payments where they differ."""
    return ComparisonResponse.of(await request.app.state.comparison.compare())
