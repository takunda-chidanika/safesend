"""POST /api/fraud/summaries over a real connection: the login, the answer and every error."""
import asyncio
import json
import logging
import time
from collections.abc import AsyncIterator, Iterator
from dataclasses import replace
from datetime import datetime
from uuid import UUID, uuid4

import asyncpg
import pytest

from app.config import daily_job
from app.config.settings import Settings
from app.enums.mode import Mode
from app.repository import postgres_summary_store
from tests.events import requested
from tests.keycloak import LocalKeycloak, State, claims, local_keycloak
from tests.test_comparison_api import assert_problem, bad_tokens
from tests.test_summary_store import counts, score
from tests.web import SUMMARIES, Answer, Web, serving
from tests.world import World, eventually

CASE_SERVICE = UUID("d0000000-0000-4000-8000-000000000001")


@pytest.fixture(scope="module")
def shared_keycloak() -> Iterator[LocalKeycloak]:
    with local_keycloak() as keycloak:
        yield keycloak


@pytest.fixture
def keycloak(shared_keycloak: LocalKeycloak) -> Iterator[LocalKeycloak]:
    yield shared_keycloak
    shared_keycloak.state = State.UP


@pytest.fixture
async def web(settings: Settings, keycloak: LocalKeycloak) -> AsyncIterator[Web]:
    async with serving(replace(settings, jwt_keys_url=keycloak.keys_url)) as service:
        yield service


def body(transfer_id: object) -> bytes:
    return json.dumps({"transferId": str(transfer_id)}).encode()


async def ask(web: Web, token: str | None, content: bytes) -> Answer:
    return await web.call(SUMMARIES, "POST", token, content, **{"Content-Type": "application/json"})


def service_token(keycloak: LocalKeycloak) -> str:
    return keycloak.token("internal", user=CASE_SERVICE)


async def test_gives_the_case_service_the_agreed_answer(web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak):
    request, _ = await score(saved, "3500.00")

    first = await ask(web, service_token(keycloak), body(request.transfer.id))
    again = await ask(web, service_token(keycloak), body(request.transfer.id))

    assert first.status == 200, first.text
    assert first.headers["Content-Type"] == "application/json"
    created_at = first.json["createdAt"]
    assert created_at.endswith("Z") and datetime.fromisoformat(created_at)
    assert first.json == {
        "transferId": str(request.transfer.id), "writtenBy": "RULES",
        "whatHappened": "A payment of 3500.00 USD was held for review, with a score of 45. Before it, the sender had "
                        "no automatically approved payments.",
        "reasons": [
            {"code": "NEW_RECIPIENT",
             "explanation": "None of the sender's automatically approved payments went to this recipient."},
            {"code": "NEW_ACCOUNT_LARGE", "explanation": "The amount is over 3000.00 USD, and the sender had fewer "
                                                         "than 5 automatically approved payments."}],
        "whatToCheck": first.json["whatToCheck"], "createdAt": created_at}
    assert len(first.json["whatToCheck"]) == 2
    assert again.text == first.text
    assert await counts(saved) == (1, 1)
    actor = await saved.fetchval("SELECT actor FROM audit_log WHERE action = 'WRITE_SUMMARY'")
    assert actor == str(CASE_SERVICE)


async def test_many_requests_at_once_save_one_summary(web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak):
    request, _ = await score(saved)

    answers = await asyncio.gather(
        *(ask(web, service_token(keycloak), body(request.transfer.id)) for _ in range(8)))

    assert {answer.status for answer in answers} == {200}
    assert len({answer.text for answer in answers}) == 1
    assert await counts(saved) == (1, 1)


@pytest.mark.parametrize("amount", ["10.00", None], ids=["never held", "unknown"])
async def test_without_a_held_payment_there_is_nothing(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak, amount: str | None
):
    transfer_id = uuid4() if amount is None else (await score(saved, amount))[0].transfer.id

    answer = await ask(web, service_token(keycloak), body(transfer_id))

    assert_problem(answer, 404)
    assert str(transfer_id) not in answer.text


ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
BAD_BODIES = {
    "empty": b"", "not JSON": b"{secret-marker", "not UTF-8": b'{"transferId": "\xff"}', "null": b"null",
    "a list": b"[]", "nothing in it": b"{}", "another name": b'{"transfer_id": "' + ID.encode() + b'"}',
    "null inside": b'{"transferId": null}', "a number": b'{"transferId": 1}', "no UUID": body("secret-marker"),
    "capitals": body(ID.upper()), "without hyphens": body(ID.replace("-", "")), "with a line break": body(ID + "\n"),
    "more than agreed": json.dumps({"transferId": ID, "name": "secret-marker"}).encode(),
    "too large": body(ID) + b" " * 2000, "too deep": b"[" * 900,
}


@pytest.mark.parametrize("content", BAD_BODIES.values(), ids=BAD_BODIES.keys())
async def test_refuses_a_bad_body(
    web: Web, keycloak: LocalKeycloak, caplog: pytest.LogCaptureFixture, content: bytes
):
    with caplog.at_level(logging.DEBUG):
        answer = await ask(web, service_token(keycloak), content)

    assert_problem(answer, 400)
    assert "secret-marker" not in answer.text + caplog.text


async def test_refuses_every_bad_token_before_reading_the_body(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak
):
    expired = keycloak.sign(claims("internal", exp=int(time.time()) - 90))
    for token in (None, expired, *bad_tokens(keycloak).values()):
        assert_problem(await ask(web, token, b"not JSON"), 401)
    assert await saved.fetchval("SELECT count(*) FROM audit_log") == 0


@pytest.mark.parametrize(("roles", "reason"), [
    (["customer"], "WRONG_ROLE"), (["analyst"], "WRONG_ROLE"), (["customer", "analyst"], "WRONG_ROLE"),
    ([], "WRONG_ROLE"), (["INTERNAL"], "WRONG_ROLE"),
    (["internal", "customer"], "CONFLICTING_ROLES"), (["analyst", "internal"], "CONFLICTING_ROLES"),
])
async def test_refuses_and_records_everybody_else(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak, roles: list[str], reason: str
):
    user = uuid4()

    assert_problem(await ask(web, keycloak.token(*roles, user=user), b"not JSON"), 403)

    [entry] = await saved.fetch("SELECT * FROM audit_log")
    assert (entry["actor"], entry["action"], entry["entity_type"], entry["entity_id"]) == (
        str(user), "WRITE_SUMMARY", "USER", user)
    assert (entry["outcome"], entry["reason_code"]) == ("REFUSED", reason)


async def test_a_refusal_that_cannot_be_recorded_is_an_error_and_never_access(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak
):
    await saved.execute("ALTER TABLE audit_log ADD CONSTRAINT nothing CHECK (action <> 'WRITE_SUMMARY')")

    assert_problem(await ask(web, keycloak.token("analyst"), body(ID)), 503)


async def test_without_keys_or_a_database_it_is_unavailable(settings: Settings, keycloak: LocalKeycloak):
    async with serving(replace(settings, db_port=1, jwt_keys_url=keycloak.keys_url)) as web:
        assert_problem(await ask(web, service_token(keycloak), body(ID)), 503)
    # Nothing answers at the address of the keys in these settings.
    async with serving(settings) as web:
        assert_problem(await ask(web, service_token(keycloak), body(ID)), 503)


@pytest.mark.parametrize("method", ["GET", "HEAD", "PUT", "DELETE", "OPTIONS"])
async def test_only_post_is_answered(web: Web, keycloak: LocalKeycloak, method: str):
    answer = await web.call(SUMMARIES, method, service_token(keycloak))

    assert (answer.status, answer.headers["Allow"]) == (405, "POST")


async def test_the_description_names_the_login_and_the_body(web: Web):
    [described] = (await web.call("/openapi.json")).json["paths"][SUMMARIES].values()

    assert described["security"] == [{"token": []}]
    assert described["responses"].keys() == {"200", "400", "401", "403", "404", "500", "503"}
    schema = described["requestBody"]["content"]["application/json"]["schema"]
    assert schema["required"] == ["transferId"]


async def test_old_summaries_are_deleted_soon_after_the_start(
    settings: Settings, saved: asyncpg.Pool, keycloak: LocalKeycloak, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(daily_job, "START_SECONDS", 1)
    request, _ = await score(saved)
    async with serving(replace(settings, jwt_keys_url=keycloak.keys_url)) as web:
        assert (await ask(web, service_token(keycloak), body(request.transfer.id))).status == 200
    await saved.execute("UPDATE summaries SET created_at = created_at - interval '30 days'")

    async with serving(settings):
        async def gone() -> bool:
            return await counts(saved) == (0, 1)

        await eventually(gone)


async def test_payments_are_scored_while_summaries_hang(
    world: World, keycloak: LocalKeycloak, monkeypatch: pytest.MonkeyPatch
):
    # Longer than normal, so that the calls still wait when the payment is done, also on a slow machine.
    for limit in ("STORE_SECONDS", "CONNECTION_SECONDS"):
        monkeypatch.setattr(postgres_summary_store, limit, 10)
    monkeypatch.setattr("app.main.SUMMARY_QUERY_SECONDS", 10)
    first, second = requested(amount="5000.00"), requested()
    async with serving(replace(world.settings, fraud_mode=Mode.SHADOW, jwt_keys_url=keycloak.keys_url)) as web:
        await world.send(first)
        await world.wait_for(first)
        # Only the summaries need this table, so they wait and scoring does not.
        async with world.database.acquire() as other, other.transaction():
            await other.execute("LOCK TABLE summaries")
            calls = [asyncio.create_task(ask(web, service_token(keycloak), body(first["data"]["transferId"])))
                     for _ in range(5)]

            async def hanging() -> bool:
                return await world.database.fetchval(
                    "SELECT EXISTS (SELECT FROM pg_locks WHERE relation = 'summaries'::regclass AND NOT granted)")

            await eventually(hanging)
            await world.send(second)
            await world.wait_for(second)
            assert not any(call.done() for call in calls), "the payment had to wait for the summaries"
            assert {answer.status for answer in await asyncio.gather(*calls)} == {503}
