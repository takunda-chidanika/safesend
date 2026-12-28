from enum import StrEnum


class AiResult(StrEnum):
    """What became of a call to the AI: its text was used, or why not. Saved in ai_calls."""

    USED = "USED"
    # No complete answer.
    REFUSED = "REFUSED"
    CUT_OFF = "CUT_OFF"
    EMPTY = "EMPTY"
    TOO_SLOW = "TOO_SLOW"
    NO_CONNECTION = "NO_CONNECTION"
    KEY_REFUSED = "KEY_REFUSED"
    # Too many calls, or no credit left.
    LIMIT_REACHED = "LIMIT_REACHED"
    PROVIDER_ERROR = "PROVIDER_ERROR"
    # An answer that failed our checks.
    UNREADABLE = "UNREADABLE"
    WRONG_RULES = "WRONG_RULES"
    OUTSIDE_LIMITS = "OUTSIDE_LIMITS"
    NOT_PLAIN_TEXT = "NOT_PLAIN_TEXT"
    INVENTED_NUMBER = "INVENTED_NUMBER"
    ADVICE = "ADVICE"
