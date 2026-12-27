from typing import Protocol
from uuid import UUID

from app.enums.access_refusal import AccessRefusal


class RefusedAccessLog(Protocol):
    async def add_refused_comparison(self, user_id: UUID, reason: AccessRefusal) -> None:
        """Records in the audit log who was not allowed to read the comparison.

        Raises RefusalNotRecorded if that is not possible.
        """
        ...
