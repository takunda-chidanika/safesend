"""The way from a held payment to an AI summary, its record and the plain fallback, with a real PostgreSQL."""
import asyncio
import logging
from collections.abc import AsyncIterator, Callable, Iterator
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.client import openai_model
from app.client.openai_model import OpenAiModel
from app.config.settings import Settings
from app.domain.ai_answer import AiCall, ModelAnswer
from app.domain.ai_prompt import PROMPT_VERSION, prompt_input
from app.domain.case_summary import KEEP, CaseFacts, HeldPayment, plain_summary
from app.domain.errors import SummaryNotFound, SummaryUnavailable
from app.enums.ai_result import AiResult
from app.enums.mode import Mode
from app.enums.written_by import WrittenBy
from app.repository import migration_runner
from app.repository.postgres_summary_store import PostgresSummaryStore
from app.service.impl import ai_case_summary_service_impl as ai_service
from app.service.impl.ai_case_summary_service_impl import AiCaseSummaryServiceImpl
from app.service.impl.case_summary_service_impl import CaseSummaryServiceImpl
from app.service.impl.plain_summary_writer import PlainSummaryWriter
from tests.ai_server import KEY, AiServer, Reply, answered, error, good_text, local_ai, message
from tests.conftest import PASSWORD, free_port
from tests.events import requested
from tests.keycloak import LocalKeycloak, local_keycloak
from tests.test_database import migrate_only
from tests.test_summaries_api import ask, body, service_token
from tests.test_summary_store import BEFORE_005, MOMENT, NOW, SERVICE, counts, facts, score
from tests.web import SUMMARIES, serving
from tests.world import World, eventually


class FakeModel:
    name = "fake-model"

    def __init__(self, answer: Callable[[str], ModelAnswer]) -> None:
        self.questions: list[str] = []
        self._answer = answer

    async def ask(self, question: str) -> ModelAnswer:
        self.questions.append(question)
        # Lets the other requests run, as a real call does.
        await asyncio.sleep(0.05)
        return self._answer(question)


class HangingModel(FakeModel):
    def __init__(self) -> None:
        super().__init__(lambda _: ModelAnswer(None))
        self.asked = asyncio.Event()

    async def ask(self, question: str) -> ModelAnswer:
        self.questions.append(question)
        self.asked.set()
        await asyncio.Event().wait()


def with_ai(database: asyncpg.Pool, model: FakeModel | OpenAiModel) -> AiCaseSummaryServiceImpl:
    store = PostgresSummaryStore(database)
    return AiCaseSummaryServiceImpl(store, store, model, CaseSummaryServiceImpl(store, PlainSummaryWriter()))


async def held(database: asyncpg.Pool) -> tuple[CaseFacts, FakeModel, object]:
    """A held payment, and a model with a good answer about it."""
    request, _ = await score(database, "3500.00")
    known = await facts(database, request)
    return known, FakeModel(lambda _: ModelAnswer(None, good_text(known), 700, 200)), request.transfer.id


async def calls(database: asyncpg.Pool) -> list[asyncpg.Record]:
    return await database.fetch("SELECT * FROM ai_calls ORDER BY id")


async def test_a_good_answer_is_saved_with_its_record(saved: asyncpg.Pool):
    known, model, transfer_id = await held(saved)
    before = datetime.now(UTC)

    first = await with_ai(saved, model).summarize(transfer_id, SERVICE)

    assert first.summary.written_by is WrittenBy.AI
    assert first.summary.what_happened == "A payment of 3500.00 USD was held for review."
    [call] = await calls(saved)
    assert (call["transfer_id"], call["model"], call["prompt_version"]) == (transfer_id, "fake-model", PROMPT_VERSION)
    assert (call["input"], call["output"], call["result"]) == (prompt_input(known), good_text(known), "USED")
    assert (call["input_tokens"], call["output_tokens"]) == (700, 200)
    assert before <= call["started_at"] <= first.created_at
    assert 50 <= call["duration_ms"] < 5000
    assert await counts(saved) == (1, 1)

    assert await with_ai(saved, model).summarize(transfer_id, SERVICE) == first
    assert len(model.questions) == 1


@pytest.mark.parametrize(("answer", "result"), [
    (ModelAnswer(None, "no JSON", 700, 200), AiResult.UNREADABLE),
    (ModelAnswer(AiResult.REFUSED, "I cannot help", 700, 5), AiResult.REFUSED),
    (ModelAnswer(AiResult.NO_CONNECTION), AiResult.NO_CONNECTION),
    # PostgreSQL cannot save these characters, and nobody may lose the record because of them.
    (ModelAnswer(None, "a\x00b\ud800" + "c" * 20_000), AiResult.OUTSIDE_LIMITS),
])
async def test_with_any_problem_the_plain_summary_is_used(saved: asyncpg.Pool, answer: ModelAnswer, result: AiResult):
    known, _, transfer_id = await held(saved)

    first = await with_ai(saved, FakeModel(lambda _: answer)).summarize(transfer_id, SERVICE)

    assert first.summary == plain_summary(known)
    [call] = await calls(saved)
    assert (call["result"], call["input_tokens"], call["output_tokens"]) == (
        result, answer.input_tokens, answer.output_tokens)
    assert call["output"][:1] == answer.text[:1] and len(call["output"]) <= 10_000
    assert await counts(saved) == (1, 1)


async def test_an_unexpected_error_is_a_problem_like_any_other(
    saved: asyncpg.Pool, caplog: pytest.LogCaptureFixture
):
    known, _, transfer_id = await held(saved)

    def broken(_: str) -> ModelAnswer:
        raise RuntimeError("secret-marker")

    with caplog.at_level(logging.DEBUG):
        first = await with_ai(saved, FakeModel(broken)).summarize(transfer_id, SERVICE)

    assert first.summary == plain_summary(known)
    assert [call["result"] for call in await calls(saved)] == ["PROVIDER_ERROR"]
    assert "RuntimeError" in caplog.text
    for secret in ("secret-marker", str(transfer_id), "3500"):
        assert secret not in caplog.text


@pytest.mark.parametrize("broken", [
    "ALTER TABLE ai_calls ADD CONSTRAINT nothing CHECK (model = 'x')", "DROP TABLE ai_calls"])
async def test_without_a_record_the_text_of_the_ai_is_not_used(saved: asyncpg.Pool, broken: str):
    known, model, transfer_id = await held(saved)
    await saved.execute(broken)

    first = await with_ai(saved, model).summarize(transfer_id, SERVICE)

    assert first.summary == plain_summary(known)
    assert len(model.questions) == 1


async def test_many_requests_for_one_payment_make_one_call(saved: asyncpg.Pool):
    _, model, transfer_id = await held(saved)
    summaries = with_ai(saved, model)

    answers = await asyncio.gather(*(summaries.summarize(transfer_id, SERVICE) for _ in range(6)))

    assert len({answer.created_at for answer in answers}) == 1
    assert len(model.questions) == len(await calls(saved)) == 1
    assert await counts(saved) == (1, 1)


async def test_one_call_at_a_time(saved: asyncpg.Pool):
    running = most = 0

    class Counting(FakeModel):
        async def ask(self, question: str) -> ModelAnswer:
            nonlocal running, most
            running += 1
            most = max(most, running)
            try:
                return await super().ask(question)
            finally:
                running -= 1

    model = Counting(lambda _: ModelAnswer(None, "no JSON"))
    summaries = with_ai(saved, model)
    ids = [(await held(saved))[2] for _ in range(3)]

    await asyncio.gather(*(summaries.summarize(transfer_id, SERVICE) for transfer_id in ids))

    assert (most, len(model.questions)) == (1, 3)


async def test_two_copies_of_the_service_save_one_summary(saved: asyncpg.Pool):
    """Both can ask the AI, because each knows only its own calls. The table lets only one summary in."""
    _, model, transfer_id = await held(saved)

    one, other = await asyncio.gather(
        *(with_ai(saved, model).summarize(transfer_id, SERVICE) for _ in range(2)))

    assert one == other
    assert await counts(saved) == (1, 1)
    assert len(await calls(saved)) == len(model.questions) <= 2


async def test_the_limit_includes_waiting_for_the_turn(saved: asyncpg.Pool, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr(ai_service, "AI_SECONDS", 1)
    monkeypatch.setattr(ai_service, "MIN_CALL_SECONDS", 0.5)
    model = HangingModel()
    summaries = with_ai(saved, model)
    known, _, first_id = await held(saved)
    _, _, second_id = await held(saved)
    loop = asyncio.get_running_loop()
    started = loop.time()

    first = asyncio.create_task(summaries.summarize(first_id, SERVICE))
    await model.asked.wait()
    second = await summaries.summarize(second_id, SERVICE)

    assert (await first).summary == plain_summary(known)
    assert second.summary.written_by is WrittenBy.RULES
    assert loop.time() - started < 2
    # The second had no time left for a call, so there was none and there is no record of one.
    assert [(call["transfer_id"], call["result"]) for call in await calls(saved)] == [(first_id, "TOO_SLOW")]


@pytest.mark.parametrize(
    ("delay", "asked"), [(2.2, 0), (3.2, 0), (0, 1)], ids=["too late", "after the limit", "in time"])
async def test_a_slow_database_leaves_no_time_for_a_call(
    saved: asyncpg.Pool, monkeypatch: pytest.MonkeyPatch, delay: float, asked: int
):
    """Such a call would be paid for and then cut off."""
    monkeypatch.setattr(ai_service, "AI_SECONDS", 3)
    monkeypatch.setattr(ai_service, "MIN_CALL_SECONDS", 1)

    class SlowStore(PostgresSummaryStore):
        """Slow only after the request got its turn."""

        async def find_held_payment(self, transfer_id: UUID) -> HeldPayment | None:
            await asyncio.sleep(delay)
            return await super().find_held_payment(transfer_id)

    known, model, transfer_id = await held(saved)
    store = SlowStore(saved)
    summaries = AiCaseSummaryServiceImpl(
        store, store, model, CaseSummaryServiceImpl(store, PlainSummaryWriter()))

    first = await summaries.summarize(transfer_id, SERVICE)

    assert len(model.questions) == len(await calls(saved)) == asked
    assert first.summary.written_by is (WrittenBy.AI if asked else WrittenBy.RULES)
    assert asked or first.summary == plain_summary(known)


def test_the_answer_comes_well_before_the_case_service_gives_up():
    """It waits for 25 seconds. After the call there are only two steps in the database, which are normally short."""
    assert ai_service.AI_SECONDS == 20
    assert 0 < ai_service.MIN_CALL_SECONDS < ai_service.AI_SECONDS


async def test_a_payment_that_nobody_held_is_never_sent(saved: asyncpg.Pool):
    approved, _ = await score(saved, "10.00")
    model = FakeModel(lambda _: ModelAnswer(None))

    for transfer_id in (approved.transfer.id, uuid4()):
        with pytest.raises(SummaryNotFound):
            await with_ai(saved, model).summarize(transfer_id, SERVICE)
    assert model.questions == []


# --- With the library and a stand-in for the provider


@pytest.mark.parametrize(("reply", "result"), [
    (message({"type": "refusal", "refusal": "No"}), "REFUSED"), (error(401), "KEY_REFUSED"),
    (error(429), "LIMIT_REACHED"), (error(500), "PROVIDER_ERROR"), (Reply(b"<html>"), "PROVIDER_ERROR"),
    (Reply(b"null"), "PROVIDER_ERROR"), (Reply(hangs=True), "TOO_SLOW"),
    (None, "NO_CONNECTION"),
])
async def test_every_failure_of_the_provider_ends_in_the_plain_summary(
    saved: asyncpg.Pool, monkeypatch: pytest.MonkeyPatch, reply: Reply | None, result: str
):
    if result == "TOO_SLOW":
        monkeypatch.setattr(ai_service, "AI_SECONDS", 2)
        monkeypatch.setattr(ai_service, "MIN_CALL_SECONDS", 1)
    known, _, transfer_id = await held(saved)
    with local_ai(reply or error(500)) as ai:
        model = OpenAiModel(KEY, ai.address if reply else f"http://127.0.0.1:{free_port()}/v1")
        first = await with_ai(saved, model).summarize(transfer_id, SERVICE)
        await model.close()

    assert first.summary == plain_summary(known)
    [call] = await calls(saved)
    assert call["result"] == result
    assert KEY not in str(call) and "secret-marker" not in str(call)


# --- The whole service


@pytest.fixture(scope="module")
def keycloak() -> Iterator[LocalKeycloak]:
    with local_keycloak() as running:
        yield running


@pytest.fixture
async def ai(monkeypatch: pytest.MonkeyPatch) -> AsyncIterator[AiServer]:
    with local_ai(error(500)) as server:
        monkeypatch.setattr(openai_model, "ADDRESS", server.address)
        yield server


async def test_the_service_answers_with_the_text_of_the_ai(
    settings: Settings, saved: asyncpg.Pool, keycloak: LocalKeycloak, ai: AiServer
):
    known, _, transfer_id = await held(saved)
    ai.replies = [answered(good_text(known))]

    async with serving(replace(settings, jwt_keys_url=keycloak.keys_url, openai_api_key=KEY)) as web:
        answer = await ask(web, service_token(keycloak), body(transfer_id))

    assert (answer.status, answer.json["writtenBy"]) == (200, "AI")
    [call] = ai.received
    # IDs of the payment, its accounts and its events. None of them may leave.
    row = await saved.fetchrow("SELECT * FROM transfer_history JOIN decisions USING (transfer_id)")
    correlation_id = await saved.fetchval("SELECT correlation_id FROM audit_log LIMIT 1")
    for secret in (transfer_id, row["sender_account_id"], row["recipient_account_id"], correlation_id, SERVICE.id):
        assert str(secret) not in f"{call.headers}{call.body}"


async def test_without_a_key_nothing_is_sent(
    settings: Settings, saved: asyncpg.Pool, keycloak: LocalKeycloak, ai: AiServer
):
    _, _, transfer_id = await held(saved)

    async with serving(replace(settings, jwt_keys_url=keycloak.keys_url)) as web:
        answer = await ask(web, service_token(keycloak), body(transfer_id))

    assert (answer.status, answer.json["writtenBy"]) == (200, "RULES")
    assert ai.received == [] == await calls(saved)


async def test_payments_are_scored_while_the_ai_hangs(world: World, keycloak: LocalKeycloak, ai: AiServer):
    ai.replies = [Reply(hangs=True)]
    first, second = requested(amount="5000.00"), requested()
    settings = replace(
        world.settings, fraud_mode=Mode.SHADOW, jwt_keys_url=keycloak.keys_url, openai_api_key=KEY)
    async with serving(settings) as web:
        await world.send(first)
        await world.wait_for(first)
        call = asyncio.create_task(ask(web, service_token(keycloak), body(first["data"]["transferId"])))

        async def is_asking() -> bool:
            return len(ai.received) == 1

        await eventually(is_asking)
        await world.send(second)
        await world.wait_for(second, 1)
        assert not call.done(), "the payment had to wait for the AI"
        ai.closed.set()
        assert (await call).json["writtenBy"] == "RULES"


async def test_a_summary_is_saved_also_if_the_caller_has_given_up(
    settings: Settings, saved: asyncpg.Pool, keycloak: LocalKeycloak, ai: AiServer
):
    """So the case service gets it when it asks again."""
    ai.replies = [Reply(hangs=True)]
    _, _, transfer_id = await held(saved)
    async with serving(replace(settings, jwt_keys_url=keycloak.keys_url, openai_api_key=KEY)) as web:
        _, writer = await asyncio.open_connection("127.0.0.1", web.port)
        content = body(transfer_id)
        writer.write(f"POST {SUMMARIES} HTTP/1.1\r\nHost: x\r\nAuthorization: Bearer {service_token(keycloak)}\r\n"
                     f"Content-Length: {len(content)}\r\n\r\n".encode() + content)

        async def is_asking() -> bool:
            return len(ai.received) == 1

        async def is_saved() -> bool:
            return await counts(saved) == (1, 1)

        await eventually(is_asking)
        writer.close()
        await writer.wait_closed()
        await asyncio.sleep(0.2)
        ai.closed.set()
        await eventually(is_saved)


# --- Gone within 30 days, and migration 006


def a_call(transfer_id: object, started_at: datetime) -> AiCall:
    return AiCall(transfer_id, "model", "1", "input", "output", AiResult.USED, started_at, timedelta(seconds=1))


async def test_records_older_than_29_days_are_deleted_also_without_a_summary(saved: asyncpg.Pool):
    store = PostgresSummaryStore(saved)
    _, _, transfer_id = await held(saved)
    for age in (KEEP + MOMENT, KEEP, KEEP - MOMENT):
        await store.add_call(a_call(transfer_id, NOW - age))
    entries = await saved.fetch("SELECT * FROM audit_log ORDER BY id")

    assert await store.delete_before(NOW - KEEP) == 0

    assert [call["started_at"] for call in await calls(saved)] == [NOW - KEEP, NOW - KEEP + MOMENT]
    assert await saved.fetch("SELECT * FROM audit_log ORDER BY id") == entries


async def test_the_daily_job_also_works_after_the_ai_was_switched_off(saved: asyncpg.Pool):
    store = PostgresSummaryStore(saved)
    _, model, transfer_id = await held(saved)
    await with_ai(saved, model).summarize(transfer_id, SERVICE)
    await store.add_call(a_call(transfer_id, NOW - timedelta(days=40)))
    await saved.execute("UPDATE ai_calls SET started_at = started_at - interval '40 days'")
    await saved.execute("UPDATE summaries SET created_at = created_at - interval '40 days'")

    await CaseSummaryServiceImpl(store, PlainSummaryWriter()).delete_expired()

    assert await calls(saved) == []
    assert await counts(saved) == (0, 1)


BEFORE_006 = [*BEFORE_005, "005_summaries.sql"]


async def test_migration_006_changes_no_row_and_the_version_before_can_still_write(
    database: asyncpg.Pool, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
):
    await migrate_only(BEFORE_006, database, tmp_path, monkeypatch)
    before_ai = CaseSummaryServiceImpl(PostgresSummaryStore(database), PlainSummaryWriter())
    await before_ai.summarize((await score(database))[0].transfer.id, SERVICE)

    async def rows() -> list[list[asyncpg.Record]]:
        return [await database.fetch(f"SELECT * FROM {table} ORDER BY 1")
                for table in ("decisions", "transfer_history", "audit_log", "summaries")]

    before = await rows()
    await asyncio.gather(*(migration_runner.migrate(database) for _ in range(2)))

    assert await rows() == before
    await before_ai.summarize((await score(database))[0].transfer.id, SERVICE)
    assert await counts(database) == (2, 2)


async def test_an_ordinary_user_can_record_a_call_but_not_change_it(database: asyncpg.Pool, postgres_port: int):
    name = await database.fetchval("SELECT current_database()")
    user = f"user_{uuid4().hex}"
    await database.execute(f"CREATE ROLE {user} LOGIN PASSWORD '{PASSWORD}' NOSUPERUSER")
    await database.execute(f"ALTER SCHEMA public OWNER TO {user}")
    async with asyncpg.create_pool(host="127.0.0.1", port=postgres_port, user=user, password=PASSWORD, database=name,
                                   min_size=0) as ordinary:
        await migration_runner.migrate(ordinary)
        _, model, transfer_id = await held(ordinary)
        first = await with_ai(ordinary, model).summarize(transfer_id, SERVICE)

        assert first.summary.written_by is WrittenBy.AI
        for change in ("UPDATE ai_calls SET output = 'x'", "TRUNCATE ai_calls"):
            with pytest.raises(asyncpg.InsufficientPrivilegeError):
                await ordinary.execute(change)
        assert await PostgresSummaryStore(ordinary).delete_before(datetime.now(UTC)) == 1
        assert await calls(ordinary) == []


async def test_the_table_accepts_every_result_and_no_other(saved: asyncpg.Pool):
    store = PostgresSummaryStore(saved)
    _, _, transfer_id = await held(saved)
    for result in AiResult:
        await store.add_call(replace(a_call(transfer_id, NOW), result=result))
    with pytest.raises(SummaryUnavailable):
        await store.add_call(replace(a_call(transfer_id, NOW), result="OTHER"))
    assert len(await calls(saved)) == len(AiResult)
