"""The checks on a text from the AI. They rather refuse a good text than accept a wrong one, and never repair it.

What they cannot see: a number that was sent but is used for the wrong thing, words such as "no", "many" or "both", and
a wrong statement or advice in words that are not on the lists. So the case page shows the rules beside the text.
"""
import json
import re
from collections import Counter
from collections.abc import Iterator
from dataclasses import dataclass
from datetime import datetime, timedelta
from decimal import Decimal
from uuid import UUID

from app.domain.ai_prompt import prompt_input
from app.domain.case_summary import CaseFacts, CaseSummary, ReasonText, plain_summary
from app.enums.ai_result import AiResult
from app.enums.written_by import WrittenBy

# Far more than a good answer needs. It limits the time for the checks and the size of a record.
MAX_OUTPUT = 10_000

# Characters of links, HTML and Markdown, and anything like "example.org".
_NOT_PLAIN = re.compile(r"[<>\[\]{}`*#|\\@&]|://|www\.|[a-z0-9]\.[a-z]{2}", re.IGNORECASE)

_NUMBER = re.compile(r"[0-9]+(?:[.,][0-9]+)*")
# 1000, 1000.00 or 1,000.00.
_CLEAR_NUMBER = re.compile(r"(?:0|[1-9][0-9]*|[1-9][0-9]{0,2}(?:,[0-9]{3})+)(?:\.[0-9]+)?")
# These could turn a number that was sent into another one: 5k, 3rd, -5, .5, "5 000" and 5%. And numbers in words.
_OTHER_NUMBER = re.compile(
    r"[a-z_][0-9]|[0-9][a-z_]|(?<![a-z0-9_])-[0-9]|(?<![0-9])\.[0-9]|[0-9]\s+[0-9]|%|\bper ?cent"
    r"|\b(?:zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve"
    r"|(?:thir|four|fif|six|seven|eigh|nine)teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety"
    r"|first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|eleventh|twelfth|[a-z]+(?:teenth|tieth)"
    r"|hundred(?:s|th)?|thousand(?:s|th)?|[a-z]*illion(?:s|th)?|dozens?|couple|pair|half|quarter"
    r"|once|twice|thrice|single|double|triple|[a-z]+fold)\b", re.IGNORECASE)

# The history counts payments in these two periods. Their numbers are only in the names of the fields that are sent.
_PERIOD = re.compile(r"(?<![0-9.,])(?:10[ -]minutes?|24[ -]hours?)\b", re.IGNORECASE)

# The rules themselves use these two. They speak about earlier payments and never about this one.
_ABOUT_EARLIER_PAYMENTS = re.compile(
    r"\bautomatically approved payments?\b|\bnever approved automatically\b", re.IGNORECASE)
_ADVICE = re.compile(
    r"approv|reject|block|releas|declin|refus|cancel|permit|authori[sz]|proceed|recommend|advis|advice|suggest|should"
    r"|fraud|scam|suspicious|legitimate|genuine|freez|refund|escalat"
    r"|\b(?:den(?:y|ied|ies|ial)|allow\w*|accept\w*|must|ought|safe\w*|hold|stop|pass|go ahead"
    r"|let (?:it|this|them|the))\b",
    re.IGNORECASE)


@dataclass(frozen=True)
class ModelAnswer:
    """What came back. With a problem there is no complete answer, but there can still be some text."""

    problem: AiResult | None
    text: str = ""
    input_tokens: int | None = None
    output_tokens: int | None = None


@dataclass(frozen=True)
class AiCall:
    """The record of one call. A repeat after an error of the provider belongs to the same call."""

    transfer_id: UUID
    model: str
    prompt_version: str
    input: str
    output: str
    result: AiResult
    started_at: datetime
    duration: timedelta
    input_tokens: int | None = None
    output_tokens: int | None = None


class AnswerRefused(Exception):
    """The text of the AI cannot be used."""

    def __init__(self, result: AiResult) -> None:
        super().__init__(result)
        self.result = result


def read_answer(text: str, facts: CaseFacts) -> CaseSummary:
    """The answer as a summary, or AnswerRefused."""
    if len(text) > MAX_OUTPUT:
        raise AnswerRefused(AiResult.OUTSIDE_LIMITS)
    what_happened, reasons, what_to_check = _parts(text)
    # Counter counts each code, so a doubled rule is noticed too. The order does not matter.
    if Counter(reason.code for reason in reasons) != Counter(reason.code for reason in plain_summary(facts).reasons):
        raise AnswerRefused(AiResult.WRONG_RULES)
    try:
        summary = CaseSummary(WrittenBy.AI, what_happened, reasons, what_to_check)
    except ValueError:
        raise AnswerRefused(AiResult.OUTSIDE_LIMITS) from None
    texts = (what_happened, *(reason.explanation for reason in reasons), *what_to_check)
    if not all(_is_plain(part) for part in texts):
        raise AnswerRefused(AiResult.NOT_PLAIN_TEXT)
    sent = _numbers(" ".join(_values(json.loads(prompt_input(facts))))) - {None}
    if any(_OTHER_NUMBER.search(part) or not _numbers(_PERIOD.sub(" ", part)) <= sent for part in texts):
        raise AnswerRefused(AiResult.INVENTED_NUMBER)
    if any(_ADVICE.search(_ABOUT_EARLIER_PAYMENTS.sub(" ", part)) for part in texts):
        raise AnswerRefused(AiResult.ADVICE)
    return summary


def _parts(text: str) -> tuple[str, tuple[ReasonText, ...], tuple[str, ...]]:
    try:
        answer = json.loads(text)
    # RecursionError: thousands of brackets inside each other.
    except (ValueError, RecursionError):
        raise AnswerRefused(AiResult.UNREADABLE) from None
    # "match" compares the shape and the types in one step. **more holds the fields that nobody agreed on.
    match answer:
        case {"whatHappened": str(what_happened), "reasons": [*reasons], "whatToCheck": [*points], **more} if (
                not more and all(isinstance(point, str) for point in points)):
            return what_happened, tuple(_reason(reason) for reason in reasons), tuple(points)
    raise AnswerRefused(AiResult.UNREADABLE)


def _reason(reason: object) -> ReasonText:
    match reason:
        case {"code": str(code), "explanation": str(explanation), **more} if not more:
            return ReasonText(code, explanation)
    raise AnswerRefused(AiResult.UNREADABLE)


def _is_plain(text: str) -> bool:
    # Only ASCII, so no letter can look like another one and nothing invisible gets through. isprintable() refuses
    # line breaks and control characters.
    return text.isascii() and text.isprintable() and not text.isspace() and not _NOT_PLAIN.search(text)


def _values(sent: object) -> Iterator[str]:
    """Every value inside the JSON as text, without the names of the fields."""
    match sent:
        case dict():
            for value in sent.values():
                yield from _values(value)
        case list():
            for value in sent:
                yield from _values(value)
        case _:
            yield str(sent)


def _numbers(text: str) -> set[Decimal | None]:
    return {_value(number) for number in _NUMBER.findall(text)}


def _value(number: str) -> Decimal | None:
    """1000, 1000.00 and 1,000.00 are the same number. None if it is not clear which number is meant."""
    return Decimal(number.replace(",", "")) if _CLEAR_NUMBER.fullmatch(number) else None
