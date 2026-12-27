import re
from dataclasses import dataclass
from decimal import Decimal

CURRENCY = "USD"
# The format in contracts/: exactly two decimals, more than zero, at most 13 digits before the point.
_AMOUNT = re.compile(r"(?!0[.]00)(0|[1-9][0-9]{0,12})[.][0-9]{2}")


@dataclass(frozen=True)
class Money:
    """An amount in US dollars. A wrong amount cannot be created."""

    amount: Decimal

    def __post_init__(self) -> None:
        if not isinstance(self.amount, Decimal) or not _AMOUNT.fullmatch(str(self.amount)):
            raise ValueError("Not a valid amount")

    def __str__(self) -> str:
        return str(self.amount)
