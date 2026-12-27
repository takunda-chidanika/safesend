"""The five new rules. Each one is a plain function that answers yes or no."""
from collections.abc import Callable
from dataclasses import dataclass, replace
from datetime import timedelta
from decimal import Decimal

from app.domain.old_rule import RuleResult
from app.domain.sender_history import SenderHistory
from app.domain.transfer import Transfer
from app.enums.decision import Decision
from app.enums.reason import Reason

VELOCITY_WINDOW = timedelta(minutes=10)
VELOCITY_ATTEMPTS = 6
NEAR_LIMIT_WINDOW = timedelta(hours=24)
# How far the clock of one wallet may be ahead of another. An attempt dated later than this does not count.
CLOCK_DIFFERENCE = timedelta(minutes=5)
NEAR_LIMIT_ATTEMPTS = 3
NEAR_LIMIT_LOWEST = Decimal("4500.00")
NEAR_LIMIT_HIGHEST = Decimal("4999.99")
ENOUGH_PAST_PAYMENTS = 5
TIMES_THE_AVERAGE = 5
NEW_ACCOUNT_LIMIT = Decimal("3000.00")

REVIEW_SCORE = 40
BLOCK_SCORE = 70


@dataclass(frozen=True)
class NewResult:
    score: int
    decision: Decision
    reasons: tuple[str, ...]


def is_new_recipient(transfer: Transfer, history: SenderHistory) -> bool:
    return not history.knows_recipient


def is_high_velocity(transfer: Transfer, history: SenderHistory) -> bool:
    # + 1 is the payment being scored.
    return history.attempts_in_10_minutes + 1 >= VELOCITY_ATTEMPTS


def is_amount_unusual(transfer: Transfer, history: SenderHistory) -> bool:
    if history.approved_count < ENOUGH_PAST_PAYMENTS:
        return False
    # amount > 5 * (total / count), but without dividing, so nothing is rounded.
    return transfer.amount.amount * history.approved_count > TIMES_THE_AVERAGE * history.approved_total


def is_new_account_large(transfer: Transfer, history: SenderHistory) -> bool:
    return history.approved_count < ENOUGH_PAST_PAYMENTS and transfer.amount.amount > NEW_ACCOUNT_LIMIT


def is_just_under_limit(transfer: Transfer, history: SenderHistory) -> bool:
    is_near_limit = NEAR_LIMIT_LOWEST <= transfer.amount.amount <= NEAR_LIMIT_HIGHEST
    return is_near_limit and history.near_limit_in_24_hours + 1 >= NEAR_LIMIT_ATTEMPTS


type Rule = Callable[[Transfer, SenderHistory], bool]

# The order of the reasons in the event, and the points of each rule.
_RULES: tuple[tuple[Reason, int, Rule], ...] = (
    (Reason.NEW_RECIPIENT, 15, is_new_recipient),
    (Reason.HIGH_VELOCITY, 30, is_high_velocity),
    (Reason.AMOUNT_UNUSUAL, 35, is_amount_unusual),
    (Reason.NEW_ACCOUNT_LARGE, 30, is_new_account_large),
    (Reason.JUST_UNDER_LIMIT, 35, is_just_under_limit),
)


def score(transfer: Transfer, history: SenderHistory) -> NewResult:
    fired = [(reason, points) for reason, points, fires in _RULES if fires(transfer, history)]
    total = sum(points for _, points in fired)
    return NewResult(total, decision_for(total), tuple(reason for reason, _ in fired))


def decision_for(total: int) -> Decision:
    if total >= BLOCK_SCORE:
        return Decision.BLOCK
    if total >= REVIEW_SCORE:
        return Decision.REVIEW
    return Decision.APPROVE


def with_safeguard(new: NewResult, old: RuleResult) -> NewResult:
    """The new rules never approve what the old rule sends to a person, which is 5000.00 or more. See ADR 0008."""
    if new.decision is Decision.APPROVE and old.decision is Decision.REVIEW:
        return replace(new, decision=Decision.REVIEW, reasons=new.reasons + old.reasons)
    return new
