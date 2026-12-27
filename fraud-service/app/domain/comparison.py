from collections.abc import Mapping
from dataclasses import dataclass
from datetime import datetime
from itertools import product

from app.domain.money import Money
from app.enums.decision import Decision
from app.enums.mode import Mode

# Every pair that can occur: (old decision, new decision). The old rule never blocks.
PAIRS = tuple(product((Decision.APPROVE, Decision.REVIEW), Decision))


@dataclass(frozen=True)
class PairCount:
    old: Decision
    new: Decision
    count: int


@dataclass(frozen=True)
class DecisionCounts:
    """How many payments have a decision. Everything that can be added up is, so the numbers always fit together."""

    # Decided in LEGACY, where the new rules do not run.
    only_old_rule: int
    new_rules_failed: int
    # A pair that never occurred may be missing here. The property "pairs" always has all six.
    by_pair: Mapping[tuple[Decision, Decision], int]

    @property
    def pairs(self) -> tuple[PairCount, ...]:
        return tuple(PairCount(old, new, self.by_pair.get((old, new), 0)) for old, new in PAIRS)

    @property
    def compared(self) -> int:
        return sum(pair.count for pair in self.pairs)

    @property
    def agreed(self) -> int:
        return sum(pair.count for pair in self.pairs if pair.old is pair.new)

    @property
    def total(self) -> int:
        return self.compared + self.only_old_rule + self.new_rules_failed


@dataclass(frozen=True)
class Disagreement:
    """A payment that the two sets of rules judged differently.

    It has no IDs. Reading the comparison is not in the audit log, so it must not lead to a person.
    """

    decided_at: datetime
    amount: Money
    # The mode in which this payment was decided, which need not be the one that runs now.
    mode: Mode
    old_decision: Decision
    # What the new rules said themselves, before the safeguard. See ADR 0008.
    new_decision: Decision
    new_score: int
    new_reasons: tuple[str, ...]
    # What really happened, including the safeguard.
    final_decision: Decision


@dataclass(frozen=True)
class Comparison:
    # The mode that runs now.
    mode: Mode
    counts: DecisionCounts
    # The newest first.
    disagreements: tuple[Disagreement, ...]
    # True if there are older ones that are not in the list.
    has_more: bool
