from dataclasses import dataclass
from uuid import UUID

from app.enums.access_refusal import AccessRefusal

ANALYST = "analyst"
CUSTOMER = "customer"
INTERNAL = "internal"


@dataclass(frozen=True)
class Caller:
    """The person or the service that a valid token names."""

    id: UUID
    roles: frozenset[str]


def analyst_refusal(caller: Caller) -> AccessRefusal | None:
    """Why this person may not do what only analysts may. None means that they may."""
    if ANALYST not in caller.roles:
        return AccessRefusal.WRONG_ROLE
    # With both roles, someone could look at how their own payments were judged.
    if CUSTOMER in caller.roles:
        return AccessRefusal.CONFLICTING_ROLES
    return None


def internal_refusal(caller: Caller) -> AccessRefusal | None:
    """Why this caller may not do what only our own services may. None means that it may."""
    if INTERNAL not in caller.roles:
        return AccessRefusal.WRONG_ROLE
    # A service is never a person. Such a token means that somebody was given a role by mistake.
    if caller.roles & {ANALYST, CUSTOMER}:
        return AccessRefusal.CONFLICTING_ROLES
    return None
