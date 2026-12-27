"""The five new rules on their own, just below, at and just above each limit."""
from decimal import Decimal
from itertools import product
from uuid import uuid4

import pytest

from app.domain import old_rule
from app.domain.money import Money
from app.domain.new_rules import NewResult, decision_for, score, with_safeguard
from app.domain.sender_history import SenderHistory
from app.domain.transfer import Transfer
from app.domain.verdict import FinalResult, Verdict
from app.enums.decision import Decision
from app.enums.mode import Mode


def pay(amount: str) -> Transfer:
    return Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal(amount)))


def a_history(
    approved: int = 20, total: str = "4000.00", knows_recipient: bool = True, last_10_minutes: int = 0,
    near_limit: int = 0,
) -> SenderHistory:
    """A regular customer: 20 payments of 200.00, and the recipient is known. Nothing fires for a small payment."""
    return SenderHistory(approved, Decimal(total), knows_recipient, last_10_minutes, near_limit)


def reasons(amount: str, history: SenderHistory) -> tuple[str, ...]:
    return score(pay(amount), history).reasons


# --- Each rule


def test_a_regular_payment_fires_nothing():
    assert score(pay("200.00"), a_history()) == NewResult(0, Decision.APPROVE, ())


def test_a_recipient_is_new_until_the_first_approved_payment():
    assert score(pay("200.00"), a_history(knows_recipient=False)) == NewResult(
        15, Decision.APPROVE, ("NEW_RECIPIENT",))


@pytest.mark.parametrize(("earlier", "fires"), [(4, False), (5, True), (6, True)])
def test_the_sixth_payment_in_10_minutes_is_high_velocity(earlier: int, fires: bool):
    result = score(pay("200.00"), a_history(last_10_minutes=earlier))

    assert result.reasons == (("HIGH_VELOCITY",) if fires else ())
    assert result.score == (30 if fires else 0)


@pytest.mark.parametrize(("amount", "fires"), [("999.99", False), ("1000.00", False), ("1000.01", True)])
def test_an_amount_is_unusual_above_5_times_the_average(amount: str, fires: bool):
    result = score(pay(amount), a_history())

    assert result.reasons == (("AMOUNT_UNUSUAL",) if fires else ())
    assert result.score == (35 if fires else 0)


@pytest.mark.parametrize(("amount", "fires"), [("166.66", False), ("166.67", True)])
def test_the_average_is_never_rounded(amount: str, fires: bool):
    # The average of 200.00 over 6 payments is 33.333..., so the limit lies between these two amounts.
    assert ("AMOUNT_UNUSUAL" in reasons(amount, a_history(approved=6, total="200.00"))) is fires


@pytest.mark.parametrize(("approved", "fires"), [(4, False), (5, True), (6, True)])
def test_an_average_needs_5_past_payments(approved: int, fires: bool):
    assert ("AMOUNT_UNUSUAL" in reasons("2999.99", a_history(approved=approved, total="10.00"))) is fires


@pytest.mark.parametrize(("amount", "fires"), [("2999.99", False), ("3000.00", False), ("3000.01", True)])
def test_a_new_account_is_large_above_3000(amount: str, fires: bool):
    result = score(pay(amount), a_history(approved=0, total="0"))

    assert result.reasons == (("NEW_ACCOUNT_LARGE",) if fires else ())
    assert result.score == (30 if fires else 0)


@pytest.mark.parametrize(("approved", "fires"), [(3, False), (4, False), (5, True)])
def test_an_account_stops_being_new_at_5_past_payments(approved: int, fires: bool):
    # The average is 3000.00, so the amount is not unusual either.
    result = reasons("3000.01", a_history(approved=approved, total=f"{approved * 3000}.00"))
    assert (result == ()) is fires
    assert ("NEW_ACCOUNT_LARGE" in result) is not fires


@pytest.mark.parametrize(
    ("amount", "fires"),
    [("4499.99", False), ("4500.00", True), ("4500.01", True), ("4999.98", True), ("4999.99", True),
     ("5000.00", False)],
)
def test_just_under_the_limit_is_4500_00_to_4999_99(amount: str, fires: bool):
    result = score(pay(amount), a_history(total="40000.00", near_limit=2))

    assert result.reasons == (("JUST_UNDER_LIMIT",) if fires else ())
    assert result.score == (35 if fires else 0)


@pytest.mark.parametrize(("earlier", "fires"), [(1, False), (2, True), (3, True)])
def test_the_third_payment_just_under_the_limit_fires(earlier: int, fires: bool):
    assert ("JUST_UNDER_LIMIT" in reasons("4600.00", a_history(total="40000.00", near_limit=earlier))) is fires


# --- The score


@pytest.mark.parametrize(
    ("points", "decision"),
    [(0, "APPROVE"), (38, "APPROVE"), (39, "APPROVE"), (40, "REVIEW"), (41, "REVIEW"), (68, "REVIEW"),
     (69, "REVIEW"), (70, "BLOCK"), (71, "BLOCK"), (145, "BLOCK")],
)
def test_the_score_decides(points: int, decision: str):
    assert decision_for(points) == decision


# NEW_ACCOUNT_LARGE needs fewer than 5 past payments and AMOUNT_UNUSUAL at least 5, so they never fire together.
AVERAGES = {"AMOUNT_UNUSUAL": (5, "5.00"), "NEW_ACCOUNT_LARGE": (4, "4.00"), None: (5, "25000.00")}


@pytest.mark.parametrize(("recipient", "velocity", "near_limit"), list(product([False, True], repeat=3)))
@pytest.mark.parametrize("by_average", AVERAGES)
def test_every_combination_adds_up_with_its_reasons_in_a_fixed_order(
    recipient: bool, velocity: bool, near_limit: bool, by_average: str | None
):
    approved, total = AVERAGES[by_average]
    result = score(pay("4600.00"), a_history(approved, total, not recipient, 5 * velocity, 2 * near_limit))

    points = {"NEW_RECIPIENT": 15 * recipient, "HIGH_VELOCITY": 30 * velocity,
              "AMOUNT_UNUSUAL": 35 * (by_average == "AMOUNT_UNUSUAL"),
              "NEW_ACCOUNT_LARGE": 30 * (by_average == "NEW_ACCOUNT_LARGE"), "JUST_UNDER_LIMIT": 35 * near_limit}
    assert result.score == sum(points.values())
    assert result.reasons == tuple(code for code, number in points.items() if number)


# --- The safeguard


def live(amount: str, history: SenderHistory) -> Verdict:
    transfer = pay(amount)
    return Verdict(Mode.LIVE, old_rule.decide(transfer.amount), score(transfer, history))


REGULAR_LARGE = a_history(total="80000.00")  # 20 payments of 4000.00


@pytest.mark.parametrize(
    ("amount", "decision", "expected"),
    [("4999.99", "APPROVE", ()), ("5000.00", "REVIEW", ("AMOUNT_AT_OR_OVER_LIMIT",)),
     ("5000.01", "REVIEW", ("AMOUNT_AT_OR_OVER_LIMIT",)), ("9000.00", "REVIEW", ("AMOUNT_AT_OR_OVER_LIMIT",))],
)
def test_a_large_payment_of_a_regular_customer_still_goes_to_a_person(
    amount: str, decision: str, expected: tuple[str, ...]
):
    verdict = live(amount, REGULAR_LARGE)

    assert (verdict.final.decision, verdict.final.reasons, verdict.final.score) == (decision, expected, 0)
    # What the rules said themselves is kept, so a comparison can tell what the safeguard changed.
    assert verdict.new == NewResult(0, Decision.APPROVE, ())


def test_the_safeguard_keeps_the_score_and_adds_its_reason_last():
    verdict = live("5000.00", a_history(total="80000.00", knows_recipient=False))

    assert verdict.final == FinalResult(15, Decision.REVIEW, ("NEW_RECIPIENT", "AMOUNT_AT_OR_OVER_LIMIT"))


@pytest.mark.parametrize("decision", [Decision.REVIEW, Decision.BLOCK])
def test_the_safeguard_adds_nothing_to_a_review_or_a_block(decision: Decision):
    result = NewResult(80, decision, ("HIGH_VELOCITY",))

    assert with_safeguard(result, old_rule.decide(Money(Decimal("9000.00")))) == result


# --- Who decides


@pytest.mark.parametrize("amount", ["4999.99", "5000.00"])
@pytest.mark.parametrize("mode", [Mode.LEGACY, Mode.SHADOW])
def test_the_old_rule_decides_outside_live(mode: Mode, amount: str):
    old = old_rule.decide(Money(Decimal(amount)))
    new = NewResult(80, Decision.BLOCK, ("HIGH_VELOCITY",)) if mode is Mode.SHADOW else None

    verdict = Verdict(mode, old, new)

    assert verdict.decided_by == "OLD"
    assert (verdict.final.decision, verdict.final.reasons, verdict.final.score) == (old.decision, old.reasons, None)


def test_only_a_missing_result_in_shadow_counts_as_failed():
    old = old_rule.decide(Money(Decimal("1.00")))
    new = NewResult(0, Decision.APPROVE, ())

    assert Verdict(Mode.SHADOW, old).new_failed
    assert not Verdict(Mode.SHADOW, old, new).new_failed
    assert not Verdict(Mode.LEGACY, old).new_failed
    assert not Verdict(Mode.LIVE, old, new).new_failed


@pytest.mark.parametrize(
    ("mode", "new"), [(Mode.LIVE, None), (Mode.LEGACY, NewResult(0, Decision.APPROVE, ()))], ids=["live", "legacy"])
def test_a_verdict_that_does_not_fit_its_mode_cannot_be_created(mode: Mode, new: NewResult | None):
    with pytest.raises(ValueError):
        Verdict(mode, old_rule.decide(Money(Decimal("1.00"))), new)
