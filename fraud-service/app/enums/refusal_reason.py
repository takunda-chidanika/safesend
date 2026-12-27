from enum import StrEnum


class RefusalReason(StrEnum):
    """Why an event is wrong. Anything that has no code here is an outage, and is never set aside. See ADR 0010."""

    UNREADABLE_EVENT = "UNREADABLE_EVENT"
    DETAILS_DO_NOT_MATCH = "DETAILS_DO_NOT_MATCH"
