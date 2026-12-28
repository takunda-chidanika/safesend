from typing import Annotated

from fastapi import APIRouter, Depends, Request
from pydantic import ValidationError

from app.controller.bearer_token import bearer_token
from app.domain.caller import Caller
from app.domain.errors import BadRequest
from app.dto.problem import Problem
from app.dto.summary import SummaryRequest, SummaryResponse

router = APIRouter()

# The agreed body has about 60 bytes.
MAX_BODY_BYTES = 1024
_ERRORS = {
    400: "Not the agreed body", 401: "No valid access token", 403: "Not one of our own services",
    404: "Unknown payment, or never held for review", 500: "Unexpected error",
    503: "The login or the summary is not available right now",
}


async def only_services(request: Request, token: Annotated[str | None, Depends(bearer_token)]) -> Caller:
    return await request.app.state.summary_access.require_internal(token)


@router.post(
    "/api/fraud/summaries",
    responses={status: {"model": Problem, "description": text} for status, text in _ERRORS.items()},
    openapi_extra={"requestBody": {
        "required": True, "content": {"application/json": {"schema": SummaryRequest.model_json_schema()}}}})
async def write_summary(request: Request, caller: Annotated[Caller, Depends(only_services)]) -> SummaryResponse:
    """The summary of a held payment. Only for our own services: the gateway has no route to it."""
    # As a parameter, FastAPI would read the body before it checks the login, and without a limit.
    body = await _read_body(request)
    return SummaryResponse.of(await request.app.state.summaries.summarize(body.transfer_id, caller))


async def _read_body(request: Request) -> SummaryRequest:
    content = b""
    async for part in request.stream():
        content += part
        if len(content) > MAX_BODY_BYTES:
            raise BadRequest
    try:
        return SummaryRequest.model_validate_json(content)
    except ValidationError as error:
        raise BadRequest from error
