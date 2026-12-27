from app.enums.refusal_reason import RefusalReason


class EventRefused(Exception):
    """The event itself is wrong, so trying again does not help. Raise it only when that is certain.

    The text ends up in the log, so it never holds a value from the event.
    """

    def __init__(self, reason: RefusalReason, text: str) -> None:
        super().__init__(text)
        self.reason = reason


class ComparisonUnavailable(Exception):
    """The database did not give the comparison in time. Trying again later can help."""
