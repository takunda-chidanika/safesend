from decimal import Decimal

import pytest

from app.domain.money import Money
from app.domain.old_rule import decide
from app.enums.decision import Decision


@pytest.mark.parametrize(
    ("amount", "decision", "reasons"),
    [
        ("0.01", Decision.APPROVE, ()),
        ("4999.99", Decision.APPROVE, ()),
        ("5000.00", Decision.REVIEW, ("AMOUNT_AT_OR_OVER_LIMIT",)),
        ("5000.01", Decision.REVIEW, ("AMOUNT_AT_OR_OVER_LIMIT",)),
        ("9999999999999.99", Decision.REVIEW, ("AMOUNT_AT_OR_OVER_LIMIT",)),
    ],
)
def test_the_limit_is_exactly_5000(amount: str, decision: Decision, reasons: tuple[str, ...]):
    result = decide(Money(Decimal(amount)))

    assert result.decision == decision
    assert result.reasons == reasons
