from dataclasses import dataclass, field
from hashlib import md5
from uuid import UUID

from app.enums.refusal_reason import RefusalReason


@dataclass(frozen=True)
class RefusedEvent:
    """A bad event, exactly as it arrived, and where it was."""

    topic: str
    partition: int
    offset: int
    # repr=False keeps the content out of a log line that prints this object.
    key: bytes | None = field(repr=False)
    value: bytes | None = field(repr=False)
    reason: RefusalReason
    # None if it could not be read.
    correlation_id: UUID | None

    @property
    def position(self) -> str:
        return f"{self.topic}/{self.partition}/{self.offset}"

    @property
    def id(self) -> UUID:
        """Calculated from the position, because an unreadable event has no ID. Java's nameUUIDFromBytes gives the same.

        MD5 is only used to make an ID here, not to protect anything.
        """
        return UUID(bytes=md5(self.position.encode(), usedforsecurity=False).digest(), version=3)
