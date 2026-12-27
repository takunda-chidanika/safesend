from pydantic import BaseModel


class Problem(BaseModel):
    """An error, in the standard format of RFC 9457."""

    title: str
    status: int
    detail: str
