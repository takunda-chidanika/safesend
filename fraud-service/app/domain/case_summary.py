"""The plain summary of a held payment, put together from the reasons that decided. It needs no AI."""
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timedelta
from uuid import UUID

from app.domain.money import CURRENCY, Money
from app.domain.new_rules import (
    ENOUGH_PAST_PAYMENTS, NEAR_LIMIT_HIGHEST, NEAR_LIMIT_LOWEST, NEAR_LIMIT_WINDOW, NEW_ACCOUNT_LIMIT,
    TIMES_THE_AVERAGE, VELOCITY_WINDOW,
)
from app.domain.old_rule import AMOUNT_AT_OR_OVER_LIMIT, REVIEW_LIMIT
from app.domain.sender_history import SenderHistory
from app.enums.reason import Reason
from app.enums.written_by import WrittenBy

# The privacy notice promises at most 30 days. The job runs once a day, so a row can wait almost a day longer than this.
# With 29 days it is still gone in time. Only if the job keeps failing, or the service is off, can a row live longer.
# After that a new request would write the summary again. The case service has to prevent that, by not asking about old
# cases.
KEEP = timedelta(days=29)

# Agreed with the case service, which saves the text and shows it.
MAX_WHAT_HAPPENED = 600
MAX_REASONS = 10
MAX_CODE = 50
MAX_EXPLANATION = 300
MAX_POINTS = 3
MAX_POINT = 200


@dataclass(frozen=True)
class CaseFacts:
    """Everything that a summary may be written from. It names nobody, so a later AI cannot be sent more either."""

    amount: Money
    # None if the old check decided, because it has no score.
    score: int | None
    # Those that really decided, as in transfer.scored.
    reasons: tuple[str, ...]
    # As it was when the payment was decided. The payment itself is not in it.
    history: SenderHistory


@dataclass(frozen=True)
class HeldPayment:
    transfer_id: UUID
    correlation_id: UUID
    facts: CaseFacts


@dataclass(frozen=True)
class ReasonText:
    code: str
    explanation: str


@dataclass(frozen=True)
class CaseSummary:
    """A summary outside the agreed limits cannot be created, whoever wrote it."""

    written_by: WrittenBy
    what_happened: str
    reasons: tuple[ReasonText, ...]
    what_to_check: tuple[str, ...]

    def __post_init__(self) -> None:
        fits = (
            1 <= len(self.what_happened) <= MAX_WHAT_HAPPENED
            and 1 <= len(self.reasons) <= MAX_REASONS
            and all(1 <= len(reason.code) <= MAX_CODE for reason in self.reasons)
            and all(1 <= len(reason.explanation) <= MAX_EXPLANATION for reason in self.reasons)
            and 1 <= len(self.what_to_check) <= MAX_POINTS
            and all(1 <= len(point) <= MAX_POINT for point in self.what_to_check))
        if not fits:
            raise ValueError("The summary is outside the agreed limits")


@dataclass(frozen=True)
class SavedSummary:
    transfer_id: UUID
    summary: CaseSummary
    created_at: datetime


def plain_summary(facts: CaseFacts) -> CaseSummary:
    # Our rules give at most six reasons, so the limit only matters for rules that do not exist yet.
    reasons = facts.reasons[:MAX_REASONS]
    # dict.fromkeys() removes repeated points and keeps their order, which set() would not.
    points = tuple(dict.fromkeys(_CHECKS.get(code, _OTHER_CHECK) for code in reasons))
    return CaseSummary(
        WrittenBy.RULES, f"{_payment(facts)} {_history(facts.history)}",
        tuple(ReasonText(code, _explain(code, facts.history)) for code in reasons), points[:MAX_POINTS])


def _payment(facts: CaseFacts) -> str:
    score = "" if facts.score is None else f", with a score of {facts.score}"
    return f"A payment of {facts.amount} {CURRENCY} was held for review{score}."


def _history(history: SenderHistory) -> str:
    # "Automatically", because this service does not know which held payments a person approved later.
    count = history.approved_count
    if count == 0:
        return "Before it, the sender had no automatically approved payments."
    if count == 1:
        payments = "payment"
        recipient = "and it went to this recipient" if history.knows_recipient else "but not to this recipient"
    else:
        payments = "payments"
        recipient = (
            "at least one of them to this recipient" if history.knows_recipient else "but none to this recipient")
    return (f"Before it, the sender had {count} automatically approved {payments} with a total of "
            f"{history.approved_total:.2f} {CURRENCY}, {recipient}.")


def _explain(code: str, history: SenderHistory) -> str:
    explain = _EXPLANATIONS.get(code)
    if explain is None:
        return f'The rule "{code.replace("_", " ").lower()}" fired. It has no description yet.'
    return explain(history)


# Each text is a small function, because some of them need a number from the history. + 1 is the payment itself.
_EXPLANATIONS: dict[str, Callable[[SenderHistory], str]] = {
    Reason.NEW_RECIPIENT: lambda _: "None of the sender's automatically approved payments went to this recipient.",
    Reason.HIGH_VELOCITY: lambda history: (
        f"This was payment number {history.attempts_in_10_minutes + 1} of the sender within "
        f"{VELOCITY_WINDOW // timedelta(minutes=1)} minutes."),
    Reason.AMOUNT_UNUSUAL: lambda history: (
        f"The amount is more than {TIMES_THE_AVERAGE} times the average of the sender's {history.approved_count} "
        "automatically approved payments."),
    Reason.NEW_ACCOUNT_LARGE: lambda _: (
        f"The amount is over {NEW_ACCOUNT_LIMIT} {CURRENCY}, and the sender had fewer than {ENOUGH_PAST_PAYMENTS} "
        "automatically approved payments."),
    Reason.JUST_UNDER_LIMIT: lambda history: (
        f"This was the sender's payment number {history.near_limit_in_24_hours + 1} of {NEAR_LIMIT_LOWEST} to "
        f"{NEAR_LIMIT_HIGHEST} {CURRENCY} within {NEAR_LIMIT_WINDOW // timedelta(hours=1)} hours."),
    AMOUNT_AT_OR_OVER_LIMIT: lambda _: (
        f"The amount is {REVIEW_LIMIT} {CURRENCY} or more. Such a payment is never approved automatically."),
}
# What to look at, never what to decide.
_CHECKS: dict[str, str] = {
    Reason.NEW_RECIPIENT: "Does the sender know this recipient, and did they mean to pay them?",
    Reason.HIGH_VELOCITY: "Who received the sender's other payments of the same minutes, and do they belong together?",
    Reason.AMOUNT_UNUSUAL: "Is there a reason why this amount is so much higher than the sender's usual payments?",
    Reason.NEW_ACCOUNT_LARGE: "Is there a reason for such a large amount this early?",
    Reason.JUST_UNDER_LIMIT: "Do the payments just under the limit look like one larger amount that was split?",
    AMOUNT_AT_OR_OVER_LIMIT: "Does an amount of this size fit the sender and the recipient?",
}
_OTHER_CHECK = "What do the details of the payment say about a reason that has no description yet?"
