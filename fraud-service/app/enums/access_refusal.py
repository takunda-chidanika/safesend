from enum import StrEnum


class AccessRefusal(StrEnum):
    """Why a person who is logged in may not do something. The same codes as in the case service."""

    WRONG_ROLE = "WRONG_ROLE"
    CONFLICTING_ROLES = "CONFLICTING_ROLES"
