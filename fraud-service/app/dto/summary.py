"""The body and the answer of POST /api/fraud/summaries."""
from datetime import datetime
from typing import Annotated, Self
from uuid import UUID

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field

from app.domain.case_summary import SavedSummary
from app.dto.camel_json import CamelJson
from app.enums.written_by import WrittenBy


def _plainly_spelled(value: object) -> object:
    """Python also reads capitals, braces and other forms of a UUID. Only the usual one was agreed."""
    if not isinstance(value, str) or str(UUID(value)) != value:
        raise ValueError("Not a UUID in its usual form")
    return value


class SummaryRequest(BaseModel):
    # Anything else in the body is refused, so nobody can start to send names or notes here unnoticed.
    model_config = ConfigDict(extra="forbid")

    transfer_id: Annotated[UUID, BeforeValidator(_plainly_spelled), Field(alias="transferId")]


class ReasonResponse(CamelJson):
    code: str
    explanation: str


class SummaryResponse(CamelJson):
    transfer_id: UUID
    written_by: WrittenBy
    what_happened: str
    reasons: list[ReasonResponse]
    what_to_check: list[str]
    created_at: datetime

    @classmethod
    def of(cls, saved: SavedSummary) -> Self:
        summary = saved.summary
        return cls(
            transfer_id=saved.transfer_id, written_by=summary.written_by, what_happened=summary.what_happened,
            reasons=[ReasonResponse(code=reason.code, explanation=reason.explanation) for reason in summary.reasons],
            what_to_check=list(summary.what_to_check), created_at=saved.created_at)
