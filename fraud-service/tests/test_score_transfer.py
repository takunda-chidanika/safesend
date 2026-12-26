"""The use case on its own, with a small stand-in for each port."""
import asyncio
from dataclasses import replace
from datetime import UTC, datetime
from decimal import Decimal
from uuid import UUID, uuid4

import pytest

from app.domain.errors import EventRefused
from app.domain.money import Money
from app.domain.old_rule import RuleResult
from app.domain.saved_decision import SavedDecision
from app.domain.transfer import ScoreRequest, Transfer
from app.service.impl.score_transfer_service_impl import ScoreTransferServiceImpl


class MemoryStore:
    def __init__(self, steps: list[str]) -> None:
        self.saved: dict[UUID, SavedDecision] = {}
        self.steps = steps

    async def find(self, transfer_id: UUID) -> SavedDecision | None:
        found = self.saved.get(transfer_id)
        await asyncio.sleep(0)  # Lets another service run between reading and saving.
        return found

    async def add_if_new(self, request: ScoreRequest, result: RuleResult, event: str) -> bool:
        if request.transfer.id in self.saved:
            return False
        self.saved[request.transfer.id] = SavedDecision(request.transfer, event)
        self.steps.append("saved")
        return True

    async def add_republished(self, request: ScoreRequest) -> None:
        self.steps.append("republished")


class MemoryPublisher:
    def __init__(self, steps: list[str]) -> None:
        self.sent: list[str] = []
        self.steps = steps
        self.written = 0

    def write(self, request: ScoreRequest, result: RuleResult) -> str:
        self.written += 1
        return f"event {self.written}"

    async def publish(self, transfer: Transfer, event: str) -> None:
        self.sent.append(event)
        self.steps.append("published")


@pytest.fixture
def steps() -> list[str]:
    return []


@pytest.fixture
def store(steps: list[str]) -> MemoryStore:
    return MemoryStore(steps)


@pytest.fixture
def publisher(steps: list[str]) -> MemoryPublisher:
    return MemoryPublisher(steps)


@pytest.fixture
def request_() -> ScoreRequest:
    return ScoreRequest(Transfer(uuid4(), uuid4(), uuid4(), Money(Decimal("100.00"))), datetime.now(UTC), uuid4())


async def test_saves_before_it_publishes(
    store: MemoryStore, publisher: MemoryPublisher, steps: list[str], request_: ScoreRequest
):
    await ScoreTransferServiceImpl(store, publisher).score(request_)

    assert steps == ["saved", "published"]


async def test_a_repeat_publishes_the_saved_event_and_never_scores_again(
    store: MemoryStore, publisher: MemoryPublisher, steps: list[str], request_: ScoreRequest
):
    service = ScoreTransferServiceImpl(store, publisher)
    await service.score(request_)
    await service.score(replace(request_, correlation_id=uuid4()))

    assert publisher.sent == ["event 1", "event 1"]
    assert publisher.written == 1
    assert steps == ["saved", "published", "published", "republished"]


async def test_the_service_that_saves_second_publishes_the_first_decision(
    store: MemoryStore, publisher: MemoryPublisher, request_: ScoreRequest
):
    await asyncio.gather(*(ScoreTransferServiceImpl(store, publisher).score(request_) for _ in range(2)))

    assert publisher.written == 2, "both must have tried, or this test proves nothing"
    assert len(store.saved) == 1
    assert publisher.sent == ["event 1", "event 1"]


@pytest.mark.parametrize(
    "change",
    [{"sender_account_id": uuid4()}, {"recipient_account_id": uuid4()}, {"amount": Money(Decimal("100.01"))}],
    ids=["sender", "recipient", "amount"],
)
async def test_a_repeat_with_other_details_is_refused(
    store: MemoryStore, publisher: MemoryPublisher, request_: ScoreRequest, change: dict[str, object]
):
    service = ScoreTransferServiceImpl(store, publisher)
    await service.score(request_)

    with pytest.raises(EventRefused):
        await service.score(replace(request_, transfer=replace(request_.transfer, **change)))

    assert publisher.sent == ["event 1"]
