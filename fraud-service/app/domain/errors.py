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


class NotLoggedIn(Exception):
    """The caller sent no token."""


class TokenRefused(NotLoggedIn):
    """The caller sent a token that is not valid. Nobody is told what is wrong with it."""


class TokenCheckUnavailable(Exception):
    """The keys of Keycloak cannot be fetched, so nobody can say whether the token is valid."""


class AccessRefused(Exception):
    """The caller is logged in, but may not do this. The refusal is already in the audit log."""


class RefusalNotRecorded(Exception):
    """The refusal could not be saved in the audit log."""
