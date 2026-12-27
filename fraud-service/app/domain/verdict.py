from dataclasses import dataclass

from app.domain.new_rules import NewResult, with_safeguard
from app.domain.old_rule import RuleResult
from app.enums.decided_by import DecidedBy
from app.enums.decision import Decision
from app.enums.mode import Mode


@dataclass(frozen=True)
class FinalResult:
    """What is published. The old rule has no score."""

    score: int | None
    decision: Decision
    reasons: tuple[str, ...]


@dataclass(frozen=True)
class Verdict:
    """Both results of one payment, and which of them counts. A verdict that does not fit its mode cannot be created."""

    mode: Mode
    old: RuleResult
    # What the new rules said themselves, before the safeguard. None if they did not run or failed.
    new: NewResult | None = None

    def __post_init__(self) -> None:
        if self.mode is Mode.LIVE and self.new is None:
            raise ValueError("LIVE needs the new result")
        if self.mode is Mode.LEGACY and self.new is not None:
            raise ValueError("LEGACY has no new result")

    @property
    def new_failed(self) -> bool:
        return self.mode is Mode.SHADOW and self.new is None

    @property
    def decided_by(self) -> DecidedBy:
        return DecidedBy.NEW if self.mode is Mode.LIVE else DecidedBy.OLD

    @property
    def final(self) -> FinalResult:
        if self.mode is Mode.LIVE and self.new is not None:
            guarded = with_safeguard(self.new, self.old)
            return FinalResult(guarded.score, guarded.decision, guarded.reasons)
        return FinalResult(None, self.old.decision, self.old.reasons)
