"""How the public keys of Keycloak are fetched and kept."""
import asyncio
import time
from collections.abc import AsyncIterator, Iterator
from concurrent.futures import ThreadPoolExecutor

import pytest

from app.client import keycloak_keys
from app.client.keycloak_keys import KeycloakKeys
from app.domain.errors import TokenCheckUnavailable
from tests.keycloak import KEY_ID, LocalKeycloak, State, local_keycloak
from tests.world import eventually

DOWN = [State.FAILING, State.HANGING, State.NO_JSON, State.NO_KEYS]


@pytest.fixture
def keycloak() -> Iterator[LocalKeycloak]:
    with local_keycloak() as running:
        yield running


@pytest.fixture
async def keys(keycloak: LocalKeycloak) -> AsyncIterator[KeycloakKeys]:
    created = KeycloakKeys(keycloak.keys_url)
    yield created
    created.close()


@pytest.fixture
def soon_old(monkeypatch: pytest.MonkeyPatch) -> None:
    """What takes minutes in the service takes milliseconds here."""
    monkeypatch.setattr(keycloak_keys, "FRESH_SECONDS", 0.05)
    monkeypatch.setattr(keycloak_keys, "PAUSE_SECONDS", 0.05)


async def test_asks_once_and_then_uses_what_it_knows(keycloak: LocalKeycloak, keys: KeycloakKeys):
    assert keycloak.requests == 0, "the start asks nothing"

    found = [await keys.find(KEY_ID) for _ in range(5)]

    assert [key.key_id for key in found] == [KEY_ID] * 5
    assert keycloak.requests == 1


async def test_many_requests_at_once_ask_once(keycloak: LocalKeycloak, keys: KeycloakKeys):
    found = await asyncio.gather(*(keys.find(KEY_ID) for _ in range(200)))

    assert {key.key_id for key in found} == {KEY_ID}
    assert keycloak.requests == 1


async def test_a_key_for_encryption_is_not_used(keys: KeycloakKeys):
    assert await keys.find("encryption-key") is None


async def test_invented_key_names_do_not_ask_without_limit(
    keycloak: LocalKeycloak, keys: KeycloakKeys, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(keycloak_keys, "PAUSE_SECONDS", 60)
    await keys.find(KEY_ID)

    for number in range(100):
        assert await keys.find(f"invented-{number}") is None

    assert keycloak.requests == 1, "the last answer was a moment ago"
    assert await keys.find(KEY_ID)


async def test_finds_a_new_key_after_the_pause_although_someone_invents_names(
    keycloak: LocalKeycloak, keys: KeycloakKeys, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(keycloak_keys, "PAUSE_SECONDS", 0.3)
    await keys.find(KEY_ID)
    keycloak.change_key("new-key")

    async with asyncio.timeout(10):
        while not await keys.find("new-key"):
            await keys.find("invented")
            await asyncio.sleep(0.01)

    assert keycloak.requests == 2
    assert await keys.find(KEY_ID) is None, "the old key is gone"


@pytest.mark.parametrize("down", DOWN)
async def test_known_keys_stay_in_use_while_keycloak_is_down(
    keycloak: LocalKeycloak, keys: KeycloakKeys, soon_old: None, monkeypatch: pytest.MonkeyPatch, down: State
):
    monkeypatch.setattr(keycloak_keys, "WAIT_SECONDS", 0.3)
    await keys.find(KEY_ID)
    keycloak.state = down
    await asyncio.sleep(0.1)

    assert await keys.find(KEY_ID)
    assert keycloak.requests == 2, "it did ask again"
    # Nobody can say whether this one is new or invented.
    with pytest.raises(TokenCheckUnavailable):
        await keys.find("other")


async def test_known_keys_are_not_used_forever(
    keycloak: LocalKeycloak, keys: KeycloakKeys, soon_old: None, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(keycloak_keys, "KEEP_SECONDS", 0.2)
    await keys.find(KEY_ID)
    keycloak.state = State.FAILING
    await asyncio.sleep(0.3)

    with pytest.raises(TokenCheckUnavailable):
        await keys.find(KEY_ID)


@pytest.mark.parametrize("down", DOWN)
async def test_without_keys_it_is_unavailable_and_recovers(
    keycloak: LocalKeycloak, keys: KeycloakKeys, monkeypatch: pytest.MonkeyPatch, down: State
):
    monkeypatch.setattr(keycloak_keys, "PAUSE_SECONDS", 0.2)
    keycloak.state = down
    async with asyncio.timeout(5):
        results = await asyncio.gather(*(keys.find(KEY_ID) for _ in range(50)), return_exceptions=True)
    assert {type(result) for result in results} == {TokenCheckUnavailable}
    assert keycloak.requests == 1

    keycloak.state = State.UP

    async def found() -> bool:
        try:
            return await keys.find(KEY_ID) is not None
        except TokenCheckUnavailable:
            return False

    await eventually(found)


async def test_waiting_for_keycloak_holds_up_nothing_else(
    keycloak: LocalKeycloak, keys: KeycloakKeys, monkeypatch: pytest.MonkeyPatch
):
    monkeypatch.setattr(keycloak_keys, "WAIT_SECONDS", 60)
    monkeypatch.setattr(keycloak_keys, "STEP_SECONDS", 60)
    # asyncio's shared threads look up the addresses of Kafka and PostgreSQL. With only one, using it would show.
    asyncio.get_running_loop().set_default_executor(ThreadPoolExecutor(max_workers=1))
    hanging = KeycloakKeys(keycloak.keys_url)
    keycloak.state = State.HANGING
    waiting = [asyncio.create_task(hanging.find(KEY_ID)) for _ in range(200)]

    async def asked() -> bool:
        return keycloak.requests == 1

    await eventually(asked)
    async with asyncio.timeout(10):
        await asyncio.to_thread(time.monotonic)

    assert not any(task.done() for task in waiting)
    for task in waiting:
        task.cancel()
    await asyncio.gather(*waiting, return_exceptions=True)
    hanging.close()
