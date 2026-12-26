from decimal import Decimal
from uuid import uuid4

import pytest

from app.domain.money import Money
from app.domain.transfer import Transfer


@pytest.mark.parametrize("text", ["0.01", "3000.00", "9999999999999.99"])
def test_money_keeps_its_exact_text(text: str):
    assert str(Money(Decimal(text))) == text


@pytest.mark.parametrize(
    "amount",
    [
        Decimal("0.00"),
        Decimal("-1.00"),
        Decimal("1.0"),
        Decimal("1.000"),
        Decimal("1E+2"),
        Decimal("10000000000000.00"),
        Decimal("NaN"),
        Decimal("Infinity"),
        100.25,
        "100.00",
        True,
    ],
)
def test_money_refuses_anything_else(amount: object):
    with pytest.raises(ValueError):
        Money(amount)


def test_nobody_pays_themselves():
    account = uuid4()
    with pytest.raises(ValueError):
        Transfer(uuid4(), account, account, Money(Decimal("1.00")))
