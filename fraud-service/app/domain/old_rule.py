from dataclasses import dataclass
from decimal import Decimal

from app.domain.money import Money
from app.enums.decision import Decision

REVIEW_LIMIT = Decimal("5000.00")
AMOUNT_AT_OR_OVER_LIMIT = "AMOUNT_AT_OR_OVER_LIMIT"


@dataclass(frozen=True)
class RuleResult:
    decision: Decision
    reasons: tuple[str, ...]


def decide(amount: Money) -> RuleResult:
    """The old check: a payment of 5000.00 or more goes to a person."""
    if amount.amount >= REVIEW_LIMIT:
        return RuleResult(Decision.REVIEW, (AMOUNT_AT_OR_OVER_LIMIT,))
    return RuleResult(Decision.APPROVE, ())
