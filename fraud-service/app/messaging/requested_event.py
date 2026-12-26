"""Reads the events of contracts/transfer.requested.v1.schema.json."""
import json
import re
from collections.abc import Callable
from datetime import datetime
from decimal import Decimal, InvalidOperation
from uuid import UUID

from app.domain.errors import EventRefused
from app.domain.money import CURRENCY, Money
from app.domain.transfer import ScoreRequest, Transfer

_TYPE = "transfer.requested"
_VERSION = 1
_UTC_TIME = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,9})?Z")


def read_requested_event(value: bytes | None) -> ScoreRequest:
    event = _parse(value)
    _exact(event, "type", lambda _: _TYPE)
    version = _field(event, "version")
    # In Python True == 1, so the type is checked too.
    if type(version) is not int or version != _VERSION:
        raise _wrong("version")
    _exact(event, "eventId", UUID)
    data = _field(event, "data")
    _exact(data, "currency", lambda _: CURRENCY)
    sender = _exact(data, "senderAccountId", UUID)
    recipient = _exact(data, "recipientAccountId", UUID)
    if sender == recipient:
        raise EventRefused("The sender and the recipient are the same account")
    return ScoreRequest(
        transfer=Transfer(
            id=_exact(data, "transferId", UUID),
            sender_account_id=sender,
            recipient_account_id=recipient,
            amount=_exact(data, "amount", lambda text: Money(Decimal(text))),
        ),
        occurred_at=_utc_time(event, "occurredAt"),
        correlation_id=_exact(event, "correlationId", UUID),
    )


def _parse(value: bytes | None) -> object:
    if value is None:
        raise EventRefused("The event has no value")
    try:
        return json.loads(value.decode("utf-8"))
    except (ValueError, RecursionError):
        # "from None" drops the original error, which repeats part of the event.
        raise EventRefused("The event is not valid JSON") from None


def _field(parent: object, name: str) -> object:
    if not isinstance(parent, dict) or name not in parent:
        raise _wrong(name)
    return parent[name]


def _exact[T](parent: object, name: str, read: Callable[[str], T]) -> T:
    """Refuses any other way to write the same value, such as 077.77 or an uppercase UUID, which Python would accept."""
    text = _field(parent, name)
    if not isinstance(text, str):
        raise _wrong(name)
    try:
        value = read(text)
    except (ValueError, InvalidOperation):
        raise _wrong(name) from None
    if str(value) != text:
        raise _wrong(name)
    return value


def _utc_time(parent: object, name: str) -> datetime:
    text = _field(parent, name)
    if not isinstance(text, str) or not _UTC_TIME.fullmatch(text):
        raise _wrong(name)
    try:
        return datetime.fromisoformat(text)
    except ValueError:
        raise _wrong(name) from None


def _wrong(name: str) -> EventRefused:
    return EventRefused(f"The event has a missing or wrong {name}")
