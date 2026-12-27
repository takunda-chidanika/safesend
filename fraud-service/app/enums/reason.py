from enum import StrEnum


class Reason(StrEnum):
    """The codes of the new rules. The old rule keeps its own code."""

    NEW_RECIPIENT = "NEW_RECIPIENT"
    HIGH_VELOCITY = "HIGH_VELOCITY"
    AMOUNT_UNUSUAL = "AMOUNT_UNUSUAL"
    NEW_ACCOUNT_LARGE = "NEW_ACCOUNT_LARGE"
    JUST_UNDER_LIMIT = "JUST_UNDER_LIMIT"
