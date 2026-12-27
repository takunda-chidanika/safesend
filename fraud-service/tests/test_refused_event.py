"""The use case and the event on their own, without Kafka or PostgreSQL."""
import pytest

from app.domain.refused_event import RefusedEvent
from app.enums.refusal_reason import RefusalReason
from app.service.impl.set_aside_event_service_impl import SetAsideEventServiceImpl

EVENT = RefusedEvent(
    "transfer.scored", 3, 17, b"secret-key", b"secret-value", RefusalReason.UNREADABLE_EVENT, None)


class Port:
    """Stands in for both ports and writes down who was called."""

    def __init__(self, name: str, steps: list[str], works: bool = True) -> None:
        self.name, self.steps, self.works = name, steps, works

    async def add_if_new(self, event: RefusedEvent) -> None:
        self.steps.append(self.name)
        if not self.works:
            raise OSError

    publish = add_if_new


def test_the_id_is_the_one_that_java_calculates():
    # Printed by Java: UUID.nameUUIDFromBytes("transfer.scored/3/17".getBytes(UTF_8))
    assert EVENT.position == "transfer.scored/3/17"
    assert str(EVENT.id) == "337bc604-256e-379d-a71b-838893c77911"


def test_printing_the_event_shows_no_content():
    assert "secret" not in repr(EVENT)


async def test_the_audit_entry_comes_before_the_copy():
    steps: list[str] = []
    await SetAsideEventServiceImpl(Port("entry", steps), Port("copy", steps)).set_aside(EVENT)

    assert steps == ["entry", "copy"]


async def test_without_an_audit_entry_there_is_no_copy():
    steps: list[str] = []
    with pytest.raises(OSError):
        await SetAsideEventServiceImpl(Port("entry", steps, works=False), Port("copy", steps)).set_aside(EVENT)

    assert steps == ["entry"]
