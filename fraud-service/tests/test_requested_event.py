import json
from datetime import UTC, datetime

import pytest

from app.domain.errors import EventRefused
from app.enums.refusal_reason import RefusalReason
from app.messaging.requested_event import read_correlation_id, read_requested_event
from tests.events import MISSING, encode, requested

A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"


def test_reads_a_valid_event():
    event = requested(amount="0.01", occurredAt="2026-12-27T08:00:00.123456789Z")

    read = read_requested_event(encode(event))

    assert str(read.transfer.id) == event["data"]["transferId"]
    assert str(read.transfer.sender_account_id) == event["data"]["senderAccountId"]
    assert str(read.transfer.recipient_account_id) == event["data"]["recipientAccountId"]
    assert str(read.transfer.amount) == "0.01"
    assert str(read.correlation_id) == event["correlationId"]
    assert read.occurred_at == datetime(2026, 12, 27, 8, 0, 0, 123456, tzinfo=UTC)


def test_accepts_unknown_fields():
    event = requested()
    event["traceId"] = 1
    event["data"]["channel"] = {"name": "WEB"}

    assert str(read_requested_event(encode(event)).transfer.id) == event["data"]["transferId"]


@pytest.mark.parametrize(
    "value",
    [None, b"", b"not json", b"\xff\xfe", b"null", b"[]", b'"text"', b"{}", b"[" * 100_000, b"9" * 5000,
     encode({**requested(), "data": None}), encode({**requested(), "data": []})],
    ids=range(12),
)
def test_refuses_what_is_not_an_event(value: bytes | None):
    with pytest.raises(EventRefused) as refused:
        read_requested_event(value)

    assert refused.value.reason is RefusalReason.UNREADABLE_EVENT


@pytest.mark.parametrize(
    ("field", "value"),
    [
        ("type", "transfer.scored"),
        ("version", 2),
        ("version", True),
        ("version", "1"),
        ("version", 1.0),
        ("currency", "USD"),
        ("currency", None),
        ("amount", 3000.00),
        ("amount", 3000),
        ("amount", True),
        ("amount", "0.00"),
        ("amount", "-1.00"),
        ("amount", "3000.0"),
        ("amount", "3000"),
        ("amount", "03000.00"),
        ("amount", "+3000.00"),
        ("amount", "3000.00\n"),
        ("amount", " 3000.00"),
        ("amount", "3_000.00"),
        ("amount", "\u0663\u0660.00"),
        ("amount", "1E+2"),
        ("amount", "NaN"),
        ("amount", "10000000000000.00"),
        ("amount", "1E+999999999999999999999"),
        ("amount", "9" * 100_000),
        ("amount", "\x00"),
        ("amount", "\ud800"),
        ("eventId", "123"),
        ("eventId", "\ud800"),
        ("eventId", "9" * 100_000),
        ("eventId", A.upper()),
        ("correlationId", None),
        ("transferId", "{" + A + "}"),
        ("transferId", A.replace("-", "")),
        ("senderAccountId", A + "\n"),
        ("recipientAccountId", 5),
        ("occurredAt", "2026-12-27T08:00:00"),
        ("occurredAt", "2026-12-27T08:00:00+00:00"),
        ("occurredAt", "2026-02-30T08:00:00Z"),
        ("occurredAt", "0000-01-01T08:00:00Z"),
        ("occurredAt", "2026-12-27T08:00:60Z"),
        ("occurredAt", 5),
    ],
)
def test_refuses_a_wrong_field_and_names_it_without_its_value(field: str, value: object):
    with pytest.raises(EventRefused) as refused:
        read_requested_event(encode(requested(**{field: value})))

    assert str(refused.value) == f"The event has a missing or wrong {field}"
    assert refused.value.reason is RefusalReason.UNREADABLE_EVENT


@pytest.mark.parametrize("field", ["eventId", "type", "version", "occurredAt", "correlationId", "data", "transferId",
                                   "senderAccountId", "recipientAccountId", "amount", "currency"])
def test_every_field_is_required(field: str):
    with pytest.raises(EventRefused, match=field):
        read_requested_event(encode(requested(**{field: MISSING})))


def test_refuses_the_same_sender_and_recipient():
    with pytest.raises(EventRefused) as refused:
        read_requested_event(encode(requested(senderAccountId=A, recipientAccountId=A)))

    assert A not in str(refused.value)
    assert refused.value.reason is RefusalReason.UNREADABLE_EVENT


def test_reads_the_correlation_id_of_an_event_with_another_mistake():
    event = requested(amount=1)

    assert str(read_correlation_id(encode(event))) == event["correlationId"]


@pytest.mark.parametrize("value", [None, b"", b"\xff\xfe", b"[]", b"{}", b"[" * 100_000, b"9" * 5000], ids=range(7))
def test_an_unreadable_event_has_no_correlation_id(value: bytes | None):
    assert read_correlation_id(value) is None


@pytest.mark.parametrize("wrong", [MISSING, None, 5, "123", A.upper(), "{" + A + "}"])
def test_a_wrong_correlation_id_is_not_used(wrong: object):
    assert read_correlation_id(encode(requested(correlationId=wrong))) is None


def test_json_that_python_accepts_but_the_standard_does_not():
    text = json.dumps(requested()).replace('"3000.00"', "NaN")
    with pytest.raises(EventRefused):
        read_requested_event(text.encode())
