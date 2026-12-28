"""The words of the plain summary. No database is needed."""
from dataclasses import replace
from decimal import Decimal
from uuid import uuid4

import pytest

from app.domain.caller import Caller, internal_refusal
from app.domain.case_summary import CaseFacts, CaseSummary, ReasonText, plain_summary
from app.domain.money import Money
from app.domain.new_rules import NewResult, decision_for
from app.domain.old_rule import AMOUNT_AT_OR_OVER_LIMIT, REVIEW_LIMIT, decide
from app.domain.sender_history import SenderHistory
from app.domain.verdict import Verdict
from app.enums.access_refusal import AccessRefusal
from app.enums.decision import Decision
from app.enums.mode import Mode
from app.enums.reason import Reason
from app.enums.written_by import WrittenBy

HISTORY = SenderHistory(approved_count=7, approved_total=Decimal("350.50"), knows_recipient=True,
                        attempts_in_10_minutes=5, near_limit_in_24_hours=2)
FACTS = CaseFacts(Money(Decimal("4600.00")), 45, (Reason.NEW_RECIPIENT,), HISTORY)


def explained(*reasons: str) -> dict[str, str]:
    return {reason.code: reason.explanation for reason in plain_summary(replace(FACTS, reasons=reasons)).reasons}


@pytest.mark.parametrize(("code", "text"), [
    (Reason.NEW_RECIPIENT, "None of the sender's automatically approved payments went to this recipient."),
    (Reason.HIGH_VELOCITY, "This was payment number 6 of the sender within 10 minutes."),
    (Reason.AMOUNT_UNUSUAL,
     "The amount is more than 5 times the average of the sender's 7 automatically approved payments."),
    (Reason.NEW_ACCOUNT_LARGE,
     "The amount is over 3000.00 USD, and the sender had fewer than 5 automatically approved payments."),
    (Reason.JUST_UNDER_LIMIT, "This was the sender's payment number 3 of 4500.00 to 4999.99 USD within 24 hours."),
    (AMOUNT_AT_OR_OVER_LIMIT, "The amount is 5000.00 USD or more. Such a payment is never approved automatically."),
])
def test_explains_each_reason(code: str, text: str):
    assert explained(code) == {code: text}


@pytest.mark.parametrize("mode", Mode)
@pytest.mark.parametrize("points", [0, 40, 70])
def test_a_payment_over_the_limit_is_really_never_approved(mode: Mode, points: int):
    """The text about the limit says so, and it must be true in every mode."""
    new = None if mode is Mode.LEGACY else NewResult(points, decision_for(points), ("A_REASON",))

    assert Verdict(mode, decide(Money(REVIEW_LIMIT)), new).final.decision is not Decision.APPROVE


def test_explains_several_reasons_in_their_order():
    summary = plain_summary(replace(FACTS, reasons=(Reason.HIGH_VELOCITY, Reason.JUST_UNDER_LIMIT)))

    assert [reason.code for reason in summary.reasons] == ["HIGH_VELOCITY", "JUST_UNDER_LIMIT"]
    assert len(summary.what_to_check) == 2
    assert summary.written_by is WrittenBy.RULES


def test_an_unknown_reason_stays_readable():
    summary = plain_summary(replace(FACTS, reasons=("ODD_HOUR", "OTHER_RULE")))

    assert summary.reasons == (
        ReasonText("ODD_HOUR", 'The rule "odd hour" fired. It has no description yet.'),
        ReasonText("OTHER_RULE", 'The rule "other rule" fired. It has no description yet.'))
    assert len(summary.what_to_check) == 1, "the same point is not repeated"


def test_says_what_happened():
    assert plain_summary(FACTS).what_happened == (
        "A payment of 4600.00 USD was held for review, with a score of 45. Before it, the sender had 7 "
        "automatically approved payments with a total of 350.50 USD, at least one of them to this recipient.")


def test_the_old_check_has_no_score():
    text = plain_summary(replace(FACTS, score=None, reasons=(AMOUNT_AT_OR_OVER_LIMIT,))).what_happened

    assert text.startswith("A payment of 4600.00 USD was held for review. Before it,")
    assert "None" not in text and "score" not in text


def test_a_score_of_zero_is_a_score():
    assert "with a score of 0." in plain_summary(replace(FACTS, score=0)).what_happened


@pytest.mark.parametrize(("history", "text"), [
    (SenderHistory(0, Decimal(0), False, 0, 0), "the sender had no automatically approved payments."),
    (SenderHistory(1, Decimal("0.10"), False, 0, 0),
     "the sender had 1 automatically approved payment with a total of 0.10 USD, but not to this recipient."),
    (SenderHistory(1, Decimal("100.00"), True, 0, 0),
     "the sender had 1 automatically approved payment with a total of 100.00 USD, and it went to this recipient."),
    (SenderHistory(2, Decimal("0.30"), False, 0, 0),
     "the sender had 2 automatically approved payments with a total of 0.30 USD, but none to this recipient."),
    (SenderHistory(2, Decimal("0.30"), True, 0, 0),
     "the sender had 2 automatically approved payments with a total of 0.30 USD, at least one of them to this "
     "recipient."),
])
def test_describes_a_short_history(history: SenderHistory, text: str):
    assert plain_summary(replace(FACTS, history=history)).what_happened.endswith(text)


def test_never_advises_a_decision():
    every = (*Reason, AMOUNT_AT_OR_OVER_LIMIT, "UNKNOWN")
    for code in every:
        summary = plain_summary(replace(FACTS, reasons=(code,)))
        for word in ("approve ", "approve it", "reject", "block", "release", "should", "fraud"):
            assert word not in f"{summary}".lower(), (code, word)


def test_the_largest_input_stays_within_the_agreed_limits():
    largest = CaseFacts(
        Money(Decimal("9999999999999.99")), 2**31 - 1,
        (*Reason, AMOUNT_AT_OR_OVER_LIMIT, *(f"{number}".rjust(50, "X") for number in range(20))),
        SenderHistory(2**63 - 1, Decimal("9999999999999.99") * (2**63 - 1), False, 2**63 - 1, 2**63 - 1))

    # Creating a summary that is outside the limits is not possible, so this is mostly the test itself.
    summary = plain_summary(largest)

    assert 1 <= len(summary.what_happened) <= 600
    assert (len(summary.reasons), len(summary.what_to_check)) == (10, 3)
    assert max(len(reason.explanation) for reason in summary.reasons) <= 300
    assert "E+" not in summary.what_happened


GOOD = CaseSummary(WrittenBy.RULES, "a" * 600, (ReasonText("C" * 50, "e" * 300),) * 10, ("p" * 200,) * 3)


@pytest.mark.parametrize("change", [
    {"what_happened": ""}, {"what_happened": "a" * 601}, {"reasons": ()}, {"reasons": GOOD.reasons * 2},
    {"reasons": (ReasonText("", "e"),)}, {"reasons": (ReasonText("C" * 51, "e"),)},
    {"reasons": (ReasonText("C", ""),)}, {"reasons": (ReasonText("C", "e" * 301),)},
    {"what_to_check": ()}, {"what_to_check": ("p",) * 4}, {"what_to_check": ("",)}, {"what_to_check": ("p" * 201,)},
])
def test_a_summary_outside_the_limits_cannot_be_created(change: dict[str, object]):
    with pytest.raises(ValueError):
        replace(GOOD, **change)


@pytest.mark.parametrize(("roles", "refusal"), [
    ({"internal"}, None),
    ({"internal", "offline_access"}, None),
    (set(), AccessRefusal.WRONG_ROLE),
    ({"analyst"}, AccessRefusal.WRONG_ROLE),
    ({"customer"}, AccessRefusal.WRONG_ROLE),
    ({"analyst", "customer"}, AccessRefusal.WRONG_ROLE),
    ({"internal", "customer"}, AccessRefusal.CONFLICTING_ROLES),
    ({"internal", "analyst"}, AccessRefusal.CONFLICTING_ROLES),
])
def test_only_a_service_may_ask(roles: set[str], refusal: AccessRefusal | None):
    assert internal_refusal(Caller(uuid4(), frozenset(roles))) is refusal
