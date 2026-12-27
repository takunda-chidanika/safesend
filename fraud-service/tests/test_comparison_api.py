"""GET /api/fraud/comparison over a real connection: the login, the answer and every error."""
import asyncio
import logging
import time
from collections.abc import AsyncIterator, Iterator
from dataclasses import replace
from datetime import timedelta
from typing import Any
from uuid import UUID

import asyncpg
import pytest
from jwt import InsecureKeyLengthWarning

from app.config.settings import Settings
from app.enums.mode import Mode
from app.repository import postgres_comparison_reader
from tests.events import requested
from tests.keycloak import ISSUER, LocalKeycloak, State, claims, local_keycloak, new_key
from tests.test_comparison import APPROVE, BLOCK, NOW, REVIEW, SLOW_QUERY, save, verdict
from tests.web import COMPARISON, Answer, Web, serving
from tests.world import World, eventually

ANALYST = UUID("c0000000-0000-4000-8000-000000000001")
CAPITALS = "AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA"


@pytest.fixture(autouse=True)
def log(caplog: pytest.LogCaptureFixture) -> pytest.LogCaptureFixture:
    caplog.set_level(logging.DEBUG)
    return caplog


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


def assert_problem(answer: Answer, status: int) -> None:
    assert answer.status == status, answer.text
    assert answer.headers["Content-Type"] == "application/problem+json"
    assert answer.headers.get_all("Cache-Control") == ["no-store"]
    assert answer.json.keys() == {"title", "status", "detail"}
    assert answer.json["status"] == status
    for internal in ("127.0.0.1", "certs", "Traceback", "asyncpg", "SELECT", str(ANALYST)):
        assert internal not in answer.text


async def refusals(database: asyncpg.Pool) -> list[tuple[Any, ...]]:
    return [tuple(row) for row in await database.fetch(
        "SELECT actor, action, entity_type, entity_id, outcome, reason_code, event_position "
        "FROM audit_log ORDER BY id")]


def refusal(reason: str) -> tuple[Any, ...]:
    return str(ANALYST), "READ_COMPARISON", "USER", ANALYST, "REFUSED", reason, None


# --- The answer


async def test_gives_an_analyst_the_agreed_answer(web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak):
    await save(saved, verdict(Mode.SHADOW, APPROVE, REVIEW))
    await save(saved, verdict(Mode.SHADOW, REVIEW, APPROVE), NOW - timedelta(seconds=1), "5000.00")
    await save(saved, verdict(Mode.SHADOW, APPROVE, APPROVE))
    await save(saved, verdict(Mode.SHADOW, APPROVE))
    await save(saved, verdict(Mode.LEGACY, APPROVE))

    answer = await web.call(token=keycloak.token("offline_access", "analyst"))

    assert answer.status == 200
    assert answer.headers["Content-Type"] == "application/json"
    assert answer.headers.get_all("Cache-Control") == ["no-store"]
    assert answer.headers["Set-Cookie"] is None
    counts = {("APPROVE", "APPROVE"): 1, ("APPROVE", "REVIEW"): 1, ("REVIEW", "APPROVE"): 1}
    assert answer.json == {
        "mode": "SHADOW", "total": 5, "compared": 3, "agreed": 1,
        "notCompared": {"onlyOldRule": 1, "newRulesFailed": 1},
        "pairs": [{"oldDecision": old, "newDecision": new, "count": counts.get((old, new), 0)}
                  for old in ("APPROVE", "REVIEW") for new in ("APPROVE", "REVIEW", "BLOCK")],
        "disagreements": [
            {"decidedAt": "2026-12-27T18:30:00.123456Z", "amount": "3500.00", "currency": "USD", "mode": "SHADOW",
             "oldDecision": "APPROVE", "newDecision": "REVIEW", "newScore": 45,
             "newReasons": ["NEW_RECIPIENT", "NEW_ACCOUNT_LARGE"], "finalDecision": "APPROVE"},
            {"decidedAt": "2026-12-27T18:29:59.123456Z", "amount": "5000.00", "currency": "USD", "mode": "SHADOW",
             "oldDecision": "REVIEW", "newDecision": "APPROVE", "newScore": 15, "newReasons": [],
             "finalDecision": "REVIEW"}],
        "hasMore": False}
    assert await refusals(saved) == [], "reading is not recorded"


async def test_says_that_there_are_more(web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak):
    for _ in range(101):
        await save(saved, verdict(Mode.SHADOW, APPROVE, BLOCK))

    answer = (await web.call(token=keycloak.token("analyst"))).json

    assert (len(answer["disagreements"]), answer["hasMore"]) == (100, True)


async def test_accepts_a_token_for_several_audiences(web: Web, keycloak: LocalKeycloak):
    token = keycloak.sign(claims("analyst", aud=["account", "safesend-api"]))

    assert (await web.call(token=token)).status == 200


@pytest.mark.parametrize(("claim", "seconds"), [("exp", -30), ("nbf", 30), ("iat", 30)])
async def test_allows_for_clocks_that_differ_a_little(web: Web, keycloak: LocalKeycloak, claim: str, seconds: int):
    token = keycloak.sign(claims("analyst", **{claim: int(time.time()) + seconds}))

    assert (await web.call(token=token)).status == 200


# --- 401


def bad_tokens(keycloak: LocalKeycloak) -> dict[str, str]:
    """Everything that is wrong with these tokens is wrong on its own: the rest of each one is valid."""
    now = int(time.time())
    good = claims("analyst", user=ANALYST)
    content, signature = keycloak.sign(good).rsplit(".", 1)
    wrong_claims = {
        "expired": {"exp": now - 90},
        "no expiry": {"exp": None},
        "expiry is no number": {"exp": [now + 300]},
        "not yet valid": {"nbf": now + 90},
        "internal issuer": {"iss": "http://keycloak:8080/auth/realms/safesend"},
        "issuer with a slash": {"iss": ISSUER + "/"},
        "part of the issuer": {"iss": ISSUER[:-1]},
        "no issuer": {"iss": None},
        "another audience": {"aud": "account"},
        "longer audience": {"aud": "safesend-api-2"},
        "no audience": {"aud": None},
        "no user": {"sub": None},
        "user is no UUID": {"sub": "analyst-one"},
        "user is a short UUID": {"sub": "1-1-1-1-1"},
        "user is in capitals": {"sub": CAPITALS},
        "user is in braces": {"sub": "{" + CAPITALS.lower() + "}"},
        "user is a number": {"sub": 1},
    }
    return {
        "another key": keycloak.sign(good, key=new_key()),
        "unknown key": keycloak.sign(good, key=new_key(), kid="other"),
        "encryption key": keycloak.sign(good, kid="encryption-key"),
        "no key name": keycloak.without_key_name(good),
        "other RSA algorithm": keycloak.sign(good, "RS512"),
        "RSA-PSS": keycloak.sign(good, "PS256"),
        "signed with the public key": keycloak.signed_with_the_public_key(good),
        "unsigned": keycloak.unsigned(good),
        "signature removed": content + ".",
        "changed after signing": keycloak.token("analyst").rsplit(".", 1)[0] + "." + signature,
        "not a token": "contentOfTheToken",
        **{name: keycloak.sign(claims("analyst", user=ANALYST, **change)) for name, change in wrong_claims.items()},
    }


async def test_refuses_every_bad_token(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak, log: pytest.LogCaptureFixture
):
    assert (await web.call(token=keycloak.token("analyst"))).status == 200, "a good token works"
    tokens = bad_tokens(keycloak)

    for name, token in tokens.items():
        answer = await web.call(token=token)

        assert answer.status == 401, name
        assert_problem(answer, 401)
        assert answer.headers.get_all("WWW-Authenticate") == ['Bearer error="invalid_token"'], name
        for part in filter(None, token.split(".")):
            assert part not in log.text, name
            assert part not in answer.text, name
    assert log.text.count("Request answered with 401") == len(tokens)
    assert str(ANALYST) not in log.text
    assert await refusals(saved) == []


async def test_refuses_a_key_that_is_too_short(settings: Settings):
    with local_keycloak() as keycloak:
        keycloak.key = new_key(bits=1024)
        with pytest.warns(InsecureKeyLengthWarning):
            token = keycloak.token("analyst")
        async with serving(replace(settings, jwt_keys_url=keycloak.keys_url)) as web:
            assert_problem(await web.call(token=token), 401)


async def test_accepts_only_rs256_even_if_keycloak_offers_another_algorithm(settings: Settings):
    with local_keycloak() as keycloak:
        keycloak.algorithm = "PS256"
        async with serving(replace(settings, jwt_keys_url=keycloak.keys_url)) as web:
            assert_problem(await web.call(token=keycloak.sign(claims("analyst"), "PS256")), 401)


@pytest.mark.parametrize("header", [None, "", "Bearer", "Bearer ", "Basic Y3VzdG9tZXI6cGFzc3dvcmQ=", "nothing"])
async def test_refuses_a_call_without_a_token(web: Web, header: str | None):
    answer = await web.call(**({} if header is None else {"Authorization": header}))

    assert_problem(answer, 401)
    assert answer.headers.get_all("WWW-Authenticate") == ["Bearer"]


async def test_accepts_a_token_only_in_its_header(web: Web, keycloak: LocalKeycloak):
    token = keycloak.token("analyst")

    assert_problem(await web.call(f"{COMPARISON}?access_token={token}"), 401)
    assert_problem(await web.call(Cookie=f"access_token={token}"), 401)
    assert_problem(await web.call(Authorization=f"Bearer {token} {token}"), 401)


# --- 403


WRONG_ROLES: dict[str, dict[str, Any]] = {
    "customer": {"realm_access": {"roles": ["customer"]}},
    "internal": {"realm_access": {"roles": ["internal"]}},
    "no roles": {"realm_access": {"roles": []}},
    "no realm_access": {"realm_access": None},
    "capitals": {"realm_access": {"roles": ["ANALYST"]}},
    "roles is text": {"realm_access": {"roles": "analyst"}},
    "roles are not text": {"realm_access": {"roles": [1, ["analyst"], {"analyst": 1}]}},
    "realm_access is text": {"realm_access": "analyst"},
    "role of another client": {"realm_access": None, "resource_access": {"account": {"roles": ["analyst"]}}},
    "scope": {"realm_access": None, "scope": "analyst", "roles": ["analyst"]},
}


@pytest.mark.parametrize("change", WRONG_ROLES.values(), ids=WRONG_ROLES.keys())
async def test_refuses_and_records_a_user_without_the_role(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak, log: pytest.LogCaptureFixture, change: dict[str, Any]
):
    token = keycloak.sign(claims(user=ANALYST, **change))

    assert_problem(await web.call(token=token), 403)

    assert await refusals(saved) == [refusal("WRONG_ROLE")]
    assert token not in log.text


@pytest.mark.parametrize("roles", [("analyst", "customer"), ("customer", "offline_access", "analyst")])
async def test_refuses_and_records_an_analyst_who_is_also_a_customer(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak, roles: tuple[str, ...]
):
    for _ in range(2):
        assert_problem(await web.call(token=keycloak.token(*roles, user=ANALYST)), 403)

    assert await refusals(saved) == [refusal("CONFLICTING_ROLES")] * 2


async def test_a_refusal_that_cannot_be_recorded_is_an_error_and_never_access(
    web: Web, saved: asyncpg.Pool, keycloak: LocalKeycloak
):
    await saved.execute("ALTER TABLE audit_log ADD CONSTRAINT nothing CHECK (action <> 'READ_COMPARISON')")

    for roles in (["customer"], ["customer", "analyst"]):
        assert_problem(await web.call(token=keycloak.token(*roles)), 503)


# --- Other addresses, methods and errors


@pytest.mark.parametrize("path", [
    "/", "/unknown", COMPARISON + "/", "/" + COMPARISON, "/api//fraud/comparison", "/api/fraud/Comparison",
    "/api/fraud", COMPARISON + "/1", COMPARISON + "%2F", "/x/.." + COMPARISON, "/docs", "/redoc",
    "/docs/oauth2-redirect", "/health/"])
async def test_other_addresses_do_not_exist_and_are_not_redirected(web: Web, keycloak: LocalKeycloak, path: str):
    for token in (None, keycloak.token("analyst")):
        answer = await web.call(path, token=token)
        assert_problem(answer, 404)
        assert answer.headers["Location"] is None


@pytest.mark.parametrize("path", ["/api/fraud/%63omparison", COMPARISON + "?a=1"])
async def test_another_spelling_of_the_same_address_needs_a_login_too(web: Web, keycloak: LocalKeycloak, path: str):
    assert_problem(await web.call(path), 401)
    assert_problem(await web.call(path, token=keycloak.token("customer")), 403)


@pytest.mark.parametrize("method", ["HEAD", "POST", "PUT", "DELETE", "OPTIONS", "TRACE", "OTHER"])
async def test_only_get_is_answered(web: Web, keycloak: LocalKeycloak, method: str):
    answer = await web.call(method=method, token=keycloak.token("analyst"))

    assert (answer.status, answer.headers["Allow"]) == (405, "GET")
    if method == "HEAD":
        assert answer.text == ""
    else:
        assert_problem(answer, 405)


async def test_only_health_and_the_description_are_open(web: Web):
    assert (await web.call("/health")).status in (200, 503)
    document = (await web.call("/openapi.json")).json

    # A new address without a login must be added here on purpose.
    assert {path for path, calls in document["paths"].items()
            for call in calls.values() if "security" not in call} == {"/health"}
    [described] = document["paths"][COMPARISON].values()
    assert described["security"] == [{"token": []}]
    assert document["components"]["securitySchemes"]["token"]["scheme"] == "bearer"
    assert described["responses"].keys() == {"200", "401", "403", "500", "503"}


async def test_an_unexpected_error_shows_nothing(
    web: Web, keycloak: LocalKeycloak, monkeypatch: pytest.MonkeyPatch, log: pytest.LogCaptureFixture
):
    async def breaks() -> None:
        raise RuntimeError("secret-marker")

    monkeypatch.setattr(web.app.state.comparison, "compare", breaks)

    answer = await web.call(token=keycloak.token("analyst"))

    assert_problem(answer, 500)
    assert "secret-marker" not in answer.text + log.text
    assert "RuntimeError in breaks" in log.text


# --- 503, and scoring that is not disturbed


@pytest.mark.parametrize("down", [State.FAILING, State.HANGING])
async def test_without_keys_nobody_gets_in(
    web: Web, keycloak: LocalKeycloak, log: pytest.LogCaptureFixture, down: State
):
    keycloak.state = down
    token = keycloak.token("analyst")

    async with asyncio.timeout(10):
        answers = await asyncio.gather(*(web.call(token=token) for _ in range(20)))

    for answer in answers:
        assert_problem(answer, 503)
    assert token not in log.text


async def test_known_keys_still_work_while_keycloak_is_down(web: Web, keycloak: LocalKeycloak):
    assert (await web.call(token=keycloak.token("analyst"))).status == 200
    keycloak.state = State.FAILING

    assert (await web.call(token=keycloak.token("analyst"))).status == 200


async def test_a_database_that_is_down_is_unavailable(settings: Settings, keycloak: LocalKeycloak):
    async with serving(replace(settings, db_port=1, jwt_keys_url=keycloak.keys_url)) as web:
        for roles in (["analyst"], ["customer"]):
            assert_problem(await web.call(token=keycloak.token(*roles)), 503)


async def test_payments_are_scored_while_the_key_server_hangs(
    world: World, keycloak: LocalKeycloak, monkeypatch: pytest.MonkeyPatch
):
    # No limit ends the waiting here, so the calls still wait when the payment is done.
    for limit in ("WAIT_SECONDS", "STEP_SECONDS"):
        monkeypatch.setattr(f"app.client.keycloak_keys.{limit}", 60)
    keycloak.state = State.HANGING
    asked_before = keycloak.requests
    first, second = requested(), requested()
    async with serving(replace(world.settings, fraud_mode=Mode.SHADOW, jwt_keys_url=keycloak.keys_url)) as web:
        await world.send(first)
        await world.wait_for(first)
        async with asyncio.TaskGroup() as calls:
            waiting = [calls.create_task(web.app.state.access.require_analyst(keycloak.token("analyst")))
                       for _ in range(100)]

            async def asked() -> bool:
                return keycloak.requests > asked_before

            await eventually(asked)
            await world.send(second)
            await world.wait_for(second)
            assert not any(task.done() for task in waiting), "the payment had to wait for the keys"
            for task in waiting:
                task.cancel()


async def test_payments_are_scored_while_calls_wait_for_a_slow_comparison(
    world: World, keycloak: LocalKeycloak, monkeypatch: pytest.MonkeyPatch
):
    for limit in ("READ_SECONDS", "CONNECTION_SECONDS"):
        monkeypatch.setattr(postgres_comparison_reader, limit, 10)
    monkeypatch.setattr("app.main.COMPARISON_QUERY_SECONDS", 10)
    monkeypatch.setattr(postgres_comparison_reader, "COUNT_DECISIONS", SLOW_QUERY)
    event = requested()
    async with serving(replace(world.settings, jwt_keys_url=keycloak.keys_url)) as web:
        calls = [asyncio.create_task(web.call(token=keycloak.token("analyst"))) for _ in range(5)]
        await world.send(event)
        await world.wait_for(event)
        assert not any(task.done() for task in calls), "the payment had to wait for the comparisons"
        assert {answer.status for answer in await asyncio.gather(*calls)} == {503}
