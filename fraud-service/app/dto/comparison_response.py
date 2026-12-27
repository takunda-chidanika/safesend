"""The answer of GET /api/fraud/comparison. In JSON the names are in camelCase, as in the Java services."""
from datetime import datetime
from typing import Self

from pydantic import BaseModel, ConfigDict
from pydantic.alias_generators import to_camel

from app.domain.comparison import Comparison, Disagreement
from app.domain.money import CURRENCY
from app.enums.decision import Decision
from app.enums.mode import Mode


class _Json(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, validate_by_name=True)


class NotComparedResponse(_Json):
    only_old_rule: int
    new_rules_failed: int


class PairResponse(_Json):
    old_decision: Decision
    new_decision: Decision
    count: int


class DisagreementResponse(_Json):
    decided_at: datetime
    # Text, because a number in JSON is a float for most readers.
    amount: str
    currency: str
    mode: Mode
    old_decision: Decision
    new_decision: Decision
    new_score: int
    new_reasons: list[str]
    final_decision: Decision

    @classmethod
    def of(cls, row: Disagreement) -> Self:
        return cls(
            decided_at=row.decided_at, amount=str(row.amount), currency=CURRENCY, mode=row.mode,
            old_decision=row.old_decision, new_decision=row.new_decision, new_score=row.new_score,
            new_reasons=list(row.new_reasons), final_decision=row.final_decision)


class ComparisonResponse(_Json):
    mode: Mode
    total: int
    compared: int
    agreed: int
    not_compared: NotComparedResponse
    pairs: list[PairResponse]
    disagreements: list[DisagreementResponse]
    has_more: bool

    @classmethod
    def of(cls, comparison: Comparison) -> Self:
        counts = comparison.counts
        return cls(
            mode=comparison.mode, total=counts.total, compared=counts.compared, agreed=counts.agreed,
            not_compared=NotComparedResponse(
                only_old_rule=counts.only_old_rule, new_rules_failed=counts.new_rules_failed),
            pairs=[PairResponse(old_decision=pair.old, new_decision=pair.new, count=pair.count)
                   for pair in counts.pairs],
            disagreements=[DisagreementResponse.of(row) for row in comparison.disagreements],
            has_more=comparison.has_more)
