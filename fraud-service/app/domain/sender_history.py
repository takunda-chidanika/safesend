from dataclasses import dataclass
from decimal import Decimal


@dataclass(frozen=True)
class SenderHistory:
    """What the new rules need to know about a sender. The payment being scored is not in it."""

    # Only payments whose final decision was APPROVE, whoever decided.
    approved_count: int
    approved_total: Decimal
    knows_recipient: bool
    # Every attempt, whatever its decision was.
    attempts_in_10_minutes: int
    near_limit_in_24_hours: int
