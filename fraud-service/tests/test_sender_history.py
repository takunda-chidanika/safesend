"""What counts as history, with a real PostgreSQL."""
from collections.abc import AsyncIterator
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.domain.money import Money
from app.domain.sender_history import SenderHistory
from app.domain.transfer import ScoreRequest, Transfer
from app.messaging.requested_event import read_requested_event
from app.repository import sender_history_reader
from app.repository.migration_runner import migrate
from app.repository.sender_history_reader import read_history
from tests.events import encode, requested

NOW = datetime(2026, 12, 27, 8, 0, tzinfo=UTC)
SENDER, RECIPIENT = uuid4(), uuid4()


@pytest.fixture
async def connection(database: asyncpg.Pool) -> AsyncIterator[asyncpg.Connection]:
    await migrate(database)
    async with database.acquire() as connection:
        yield connection


async def paid(
    connection: asyncpg.Connection, final: str = "APPROVE", amount: str = "100.00", ago: timedelta = timedelta(),
    sender: UUID = SENDER, recipient: UUID = RECIPIENT, by: str = "NEW",
) -> None:
    transfer_id = uuid4()
    if by == "NEW":
        # The old rule never blocks. It is REVIEW here only when the final decision is.
        old = "REVIEW" if final == "REVIEW" else "APPROVE"
        await connection.execute(
            """
            INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at,
                                   new_decision, new_score, new_reasons)
            VALUES ($1, $2, $3, 'NEW', 'LIVE', 'event', now(), $3, 0, '{A_REASON}')
            """, transfer_id, old, final)
    else:
        await connection.execute(
            """
            INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at)
            VALUES ($1, $2, $2, 'OLD', 'LEGACY', 'event', now())
            """, transfer_id, final)
    await connection.execute("INSERT INTO transfer_history VALUES ($1, $2, $3, $4, $5)",
                             transfer_id, sender, recipient, Decimal(amount), NOW - ago)


async def history(connection: asyncpg.Connection, now: datetime = NOW) -> SenderHistory:
    transfer = Transfer(uuid4(), SENDER, RECIPIENT, Money(Decimal("100.00")))
    return await read_history(connection, ScoreRequest(transfer, now, uuid4()))


async def test_a_new_sender_has_an_empty_history(connection: asyncpg.Connection):
    assert await history(connection) == SenderHistory(0, Decimal(0), False, 0, 0)


@pytest.mark.parametrize("by", ["OLD", "NEW"])
async def test_an_approved_payment_counts_whoever_decided(connection: asyncpg.Connection, by: str):
    await paid(connection, amount="0.10", by=by)
    await paid(connection, amount="0.20", by=by)

    found = await history(connection)

    assert (found.approved_count, found.approved_total, found.knows_recipient) == (2, Decimal("0.30"), True)


@pytest.mark.parametrize("final", ["REVIEW", "BLOCK"])
async def test_a_payment_that_was_not_approved_is_an_attempt_but_not_a_past_payment(
    connection: asyncpg.Connection, final: str
):
    await paid(connection, final, amount="4600.00")

    assert await history(connection) == SenderHistory(0, Decimal(0), False, 1, 1)


async def test_another_senders_payments_do_not_count(connection: asyncpg.Connection):
    await paid(connection, sender=uuid4(), amount="4600.00")

    assert await history(connection) == SenderHistory(0, Decimal(0), False, 0, 0)


async def test_a_payment_to_somebody_else_does_not_make_the_recipient_known(connection: asyncpg.Connection):
    await paid(connection, recipient=uuid4())

    assert not (await history(connection)).knows_recipient


MOMENT = timedelta(microseconds=1)


@pytest.mark.parametrize(
    ("ago", "counts"),
    [(timedelta(minutes=9, seconds=59), 1), (timedelta(minutes=10) - MOMENT, 1), (timedelta(minutes=10), 0),
     (timedelta(minutes=10) + MOMENT, 0), (timedelta(seconds=-2), 1), (-timedelta(minutes=5), 1),
     (-timedelta(minutes=5) - MOMENT, 0), (-timedelta(days=365), 0)],
    ids=["9:59", "just inside", "exactly 10 minutes", "just outside", "a clock that is ahead", "5 minutes ahead",
         "more than 5 minutes ahead", "far in the future"],
)
async def test_the_10_minutes(connection: asyncpg.Connection, ago: timedelta, counts: int):
    await paid(connection, ago=ago)

    assert (await history(connection)).attempts_in_10_minutes == counts


@pytest.mark.parametrize(
    ("ago", "counts"),
    [(timedelta(hours=23, minutes=59, seconds=59), 1), (timedelta(hours=24) - MOMENT, 1), (timedelta(hours=24), 0),
     (timedelta(hours=24) + MOMENT, 0), (timedelta(seconds=-2), 1), (-timedelta(minutes=5), 1),
     (-timedelta(minutes=5) - MOMENT, 0), (-timedelta(days=365), 0)],
    ids=["23:59:59", "just inside", "exactly 24 hours", "just outside", "a clock that is ahead", "5 minutes ahead",
         "more than 5 minutes ahead", "far in the future"],
)
async def test_the_24_hours(connection: asyncpg.Connection, ago: timedelta, counts: int):
    await paid(connection, ago=ago, amount="4600.00")

    assert (await history(connection)).near_limit_in_24_hours == counts


@pytest.mark.parametrize(
    ("amount", "counts"),
    [("4499.99", 0), ("4500.00", 1), ("4500.01", 1), ("4999.98", 1), ("4999.99", 1), ("5000.00", 0)])
async def test_the_amounts_just_under_the_limit(connection: asyncpg.Connection, amount: str, counts: int):
    await paid(connection, amount=amount)

    assert (await history(connection)).near_limit_in_24_hours == counts


async def test_an_event_with_nanoseconds_is_compared_in_microseconds(connection: asyncpg.Connection):
    request = read_requested_event(encode(requested(
        senderAccountId=str(SENDER), recipientAccountId=str(RECIPIENT), occurredAt="2026-12-27T08:00:00.000001999Z")))
    await paid(connection, ago=timedelta(minutes=10))
    await paid(connection, ago=timedelta(minutes=10) - 2 * MOMENT)

    assert (await read_history(connection, request)).attempts_in_10_minutes == 1


async def test_a_sender_with_many_rows_is_found_through_the_index(connection: asyncpg.Connection):
    await connection.execute(
        """
        WITH added AS (
            INSERT INTO decisions (transfer_id, old_decision, final_decision, decided_by, mode, event, decided_at)
            SELECT gen_random_uuid(), 'APPROVE', 'APPROVE', 'OLD', 'LEGACY', 'event', now()
            FROM generate_series(1, 40000) RETURNING transfer_id
        ), numbered AS (SELECT transfer_id, row_number() OVER () AS number FROM added)
        INSERT INTO transfer_history
        SELECT transfer_id, CASE WHEN number <= 2000 THEN $1::uuid ELSE gen_random_uuid() END, $2::uuid, 100.00,
               $3::timestamptz - number * interval '1 minute'
        FROM numbered
        """, SENDER, RECIPIENT, NOW)
    await connection.execute("ANALYZE")

    plan = await connection.fetch(
        "EXPLAIN ANALYZE " + sender_history_reader.READ_HISTORY, SENDER, RECIPIENT, NOW - timedelta(minutes=10),
        NOW - timedelta(hours=24), NOW + timedelta(minutes=5), Decimal("4500.00"), Decimal("4999.99"))
    text = "\n".join(row[0] for row in plan)

    assert "transfer_history_by_sender" in text
    assert "Seq Scan on transfer_history" not in text, text
    assert (await history(connection)).approved_count == 2000
