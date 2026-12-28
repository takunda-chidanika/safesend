"""Turns every error into problem details. Never repeats a value from the request, in the answer or in the log."""
import logging
import traceback
from collections.abc import Awaitable, Callable, Mapping
from http import HTTPStatus

from fastapi import FastAPI, Request, Response
from fastapi.responses import JSONResponse
from starlette.exceptions import HTTPException

from app.domain.errors import (
    AccessRefused, BadRequest, ComparisonUnavailable, NotLoggedIn, RefusalNotRecorded, SummaryNotFound,
    SummaryUnavailable, TokenCheckUnavailable, TokenRefused,
)
from app.dto.problem import Problem

log = logging.getLogger(__name__)

# The status, the text and the headers for each of our errors. Python uses the entry of the class itself, or else that
# of the class it inherits from.
_ANSWERS: dict[type[Exception], tuple[HTTPStatus, str, dict[str, str]]] = {
    NotLoggedIn: (
        HTTPStatus.UNAUTHORIZED, "This call needs a valid access token", {"WWW-Authenticate": "Bearer"}),
    TokenRefused: (
        HTTPStatus.UNAUTHORIZED, "This call needs a valid access token",
        {"WWW-Authenticate": 'Bearer error="invalid_token"'}),
    AccessRefused: (HTTPStatus.FORBIDDEN, "Your role does not allow this", {}),
    TokenCheckUnavailable: (
        HTTPStatus.SERVICE_UNAVAILABLE, "The access token cannot be checked right now. Try again later.", {}),
    RefusalNotRecorded: (HTTPStatus.SERVICE_UNAVAILABLE, "This is not possible right now. Try again later.", {}),
    ComparisonUnavailable: (
        HTTPStatus.SERVICE_UNAVAILABLE, "The comparison is not available right now. Try again later.", {}),
    BadRequest: (HTTPStatus.BAD_REQUEST, "The body must be JSON with a transferId and nothing else", {}),
    SummaryNotFound: (HTTPStatus.NOT_FOUND, "There is no held payment with this ID", {}),
    SummaryUnavailable: (
        HTTPStatus.SERVICE_UNAVAILABLE, "The summary is not available right now. Try again later.", {}),
}
_FRAMEWORK_DETAILS = {
    HTTPStatus.NOT_FOUND: "There is nothing at this address",
    HTTPStatus.METHOD_NOT_ALLOWED: "This address does not support this method",
}


def add_problem_details(app: FastAPI) -> None:
    for kind in _ANSWERS:
        app.add_exception_handler(kind, _our_error)
    app.add_exception_handler(HTTPException, _framework_error)
    # A handler for Exception would not be enough: the error would still go on to the log, with its text.
    app.middleware("http")(_last_resort)


async def _our_error(_: Request, error: Exception) -> Response:
    status, detail, headers = _ANSWERS[type(error)]
    level = logging.WARNING if status >= HTTPStatus.INTERNAL_SERVER_ERROR else logging.INFO
    # The kinds only, because the text of a library's error can repeat what was sent.
    cause = f" from {type(error.__cause__).__name__}" if error.__cause__ else ""
    log.log(level, "Request answered with %s, %s%s", status.value, type(error).__name__, cause)
    return _problem(status, detail, headers)


async def _framework_error(_: Request, error: HTTPException) -> Response:
    """An unknown address, or a method that it does not have."""
    status = HTTPStatus(error.status_code)
    return _problem(status, _FRAMEWORK_DETAILS.get(status, status.phrase), error.headers)


async def _last_resort(request: Request, call_next: Callable[[Request], Awaitable[Response]]) -> Response:
    try:
        response = await call_next(request)
    except Exception as error:
        place = traceback.extract_tb(error.__traceback__)[-1]
        log.error("Request failed: %s in %s, line %s", type(error).__name__, place.name, place.lineno)
        response = _problem(HTTPStatus.INTERNAL_SERVER_ERROR, "Something went wrong. Try again later.")
    # No browser or proxy may keep an answer for the next person.
    response.headers["Cache-Control"] = "no-store"
    return response


def _problem(status: HTTPStatus, detail: str, headers: Mapping[str, str] | None = None) -> Response:
    problem = Problem(title=status.phrase, status=status.value, detail=detail)
    return JSONResponse(problem.model_dump(), status.value, headers, media_type="application/problem+json")
