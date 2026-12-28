"""Starts the real process, as the container does."""
import asyncio
import contextlib
import http.client
import os
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
from dataclasses import replace
from pathlib import Path

import pytest
from aiokafka.admin import NewTopic

from app.repository.migration_runner import migrate
from tests.ai_server import KEY, Reply, local_ai
from tests.conftest import PASSWORD, free_port
from tests.events import requested
from tests.keycloak import ISSUER, local_keycloak
from tests.test_summary_store import score
from tests.web import COMPARISON, SUMMARIES
from tests.world import World, eventually

SERVICE = Path(__file__).resolve().parents[1]
GOOD = {
    "FRAUD_MODE": "LEGACY",
    "DB_HOST": "127.0.0.1",
    "DB_NAME": "fraud_db",
    "DB_USER": "fraud_user",
    "DB_PASSWORD": PASSWORD,
    "KAFKA_BOOTSTRAP_SERVERS": "127.0.0.1:1",
    "JWT_ISSUER": ISSUER,
    "JWT_KEYS_URL": "http://127.0.0.1:1/certs",
}


def start(environment: dict[str, str], port: int, before: str = "") -> subprocess.Popen[str]:
    # Port 8000 may be in use on this machine.
    command = f"{before}import app.main; app.main.PORT = {port}; app.main.main()"
    return subprocess.Popen([sys.executable, "-c", command], cwd=SERVICE, text=True,
                            env={"PATH": os.environ["PATH"], **environment},
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


@pytest.mark.parametrize("mode", ["live", "OTHER", None])
def test_the_process_refuses_to_start_without_a_known_mode(mode: str | None):
    environment = {**GOOD, "FRAUD_MODE": mode} if mode else {k: v for k, v in GOOD.items() if k != "FRAUD_MODE"}

    process = start(environment, free_port())
    output, _ = process.communicate(timeout=20)

    assert process.returncode == 1
    assert "FRAUD_MODE" in output
    assert "Traceback" not in output


@pytest.mark.parametrize("name", ["JWT_ISSUER", "JWT_KEYS_URL"])
def test_the_process_refuses_to_start_without_the_login_settings(name: str):
    process = start({key: value for key, value in GOOD.items() if key != name}, free_port())
    output, _ = process.communicate(timeout=20)

    assert process.returncode == 1
    assert name in output
    assert "Traceback" not in output


def health(port: int) -> int | None:
    try:
        with urllib.request.urlopen(f"http://127.0.0.1:{port}/health", timeout=5) as response:
            return response.status
    except urllib.error.HTTPError as error:
        return error.code
    except OSError:
        return None


async def test_the_process_reports_its_health_scores_and_stops_cleanly(world: World):
    port = free_port()
    settings = world.settings
    environment = {**GOOD, "DB_PORT": str(settings.db_port), "DB_NAME": settings.db_name, "DB_USER": settings.db_user,
                   "KAFKA_BOOTSTRAP_SERVERS": settings.kafka_bootstrap_servers}
    process = start(environment, port)

    async def answers(status: int) -> bool:
        return await asyncio.to_thread(health, port) == status

    try:
        # The real topics do not exist yet.
        await eventually(lambda: answers(503))
        await world.admin.create_topics([NewTopic(name, 1, 1) for name in ("transfer.requested", "transfer.scored")])
        await eventually(lambda: answers(200), seconds=60)

        event = requested()
        real = World(replace(settings, requested_topic="transfer.requested"), world.database, world.producer,
                     world.output, world.admin)
        await real.send(event)
        await eventually(real.decisions)

        stopped_at = time.monotonic()
        process.send_signal(signal.SIGTERM)
        output, _ = await asyncio.to_thread(process.communicate, timeout=20)
        # Docker kills the container after 10 seconds.
        assert time.monotonic() - stopped_at < 9
        assert process.returncode in (0, -signal.SIGTERM)
        assert "Traceback" not in output
        assert PASSWORD not in output
        assert event["data"]["transferId"] not in output
    finally:
        process.kill()


async def test_stops_in_time_while_a_comparison_and_a_payment_hang(world: World):
    port, settings = free_port(), world.settings
    await world.create_topics_if_missing("transfer.requested", "transfer.scored")
    real = World(replace(settings, requested_topic="transfer.requested"), world.database, world.producer,
                 world.output, world.admin)
    with local_keycloak() as keycloak:
        process = start({**GOOD, "DB_PORT": str(settings.db_port), "DB_NAME": settings.db_name,
                         "DB_USER": settings.db_user, "KAFKA_BOOTSTRAP_SERVERS": settings.kafka_bootstrap_servers,
                         "JWT_KEYS_URL": keycloak.keys_url}, port)
        token = keycloak.token("analyst")

        async def is_reading() -> bool:
            return await asyncio.to_thread(health, port) == 200

        def compare() -> None:
            # Also in the address, where nobody should send it. Not even then may it reach the log.
            call = urllib.request.Request(f"http://127.0.0.1:{port}{COMPARISON}?access_token={token}",
                                          headers={"Authorization": f"Bearer {token}"})
            with contextlib.suppress(OSError, http.client.HTTPException):
                urllib.request.urlopen(call, timeout=20).close()

        async def waiting(count: int) -> bool:
            return count == await world.database.fetchval(
                "SELECT count(DISTINCT pid) FROM pg_locks WHERE relation = 'decisions'::regclass AND NOT granted")

        try:
            await eventually(is_reading, seconds=60)
            async with world.database.acquire() as other, other.transaction():
                await other.execute("LOCK TABLE decisions")
                await real.send(requested())
                await eventually(lambda: waiting(1))
                comparing = asyncio.create_task(asyncio.to_thread(compare))
                await eventually(lambda: waiting(2))

                stopped_at = time.monotonic()
                process.send_signal(signal.SIGTERM)
                output, _ = await asyncio.to_thread(process.communicate, timeout=20)
                # Docker kills the container after 10 seconds.
                assert time.monotonic() - stopped_at < 9
            await comparing
            assert process.returncode in (0, -signal.SIGTERM)
            assert token not in output
        finally:
            process.kill()


async def test_stops_in_time_while_the_ai_hangs(world: World):
    port, settings = free_port(), world.settings
    await migrate(world.database)
    request, _ = await score(world.database)
    with local_keycloak() as keycloak, local_ai(Reply(hangs=True)) as ai:
        process = start({**GOOD, "DB_PORT": str(settings.db_port), "DB_NAME": settings.db_name,
                         "DB_USER": settings.db_user, "JWT_KEYS_URL": keycloak.keys_url, "OPENAI_API_KEY": KEY},
                        port, f"import app.client.openai_model as model; model.ADDRESS = '{ai.address}'; ")

        async def is_running() -> bool:
            return await asyncio.to_thread(health, port) is not None

        async def is_asking() -> bool:
            return len(ai.received) == 1

        def summarize() -> None:
            call = urllib.request.Request(
                f"http://127.0.0.1:{port}{SUMMARIES}", f'{{"transferId": "{request.transfer.id}"}}'.encode(),
                {"Authorization": f"Bearer {keycloak.token('internal')}", "Content-Type": "application/json"})
            with contextlib.suppress(OSError, http.client.HTTPException):
                urllib.request.urlopen(call, timeout=20).close()

        try:
            await eventually(is_running, seconds=60)
            asking = asyncio.create_task(asyncio.to_thread(summarize))
            await eventually(is_asking)

            stopped_at = time.monotonic()
            process.send_signal(signal.SIGTERM)
            output, _ = await asyncio.to_thread(process.communicate, timeout=20)
            # Docker kills the container after 10 seconds.
            assert time.monotonic() - stopped_at < 9
            await asking
            assert process.returncode in (0, -signal.SIGTERM)
            assert KEY not in output
        finally:
            process.kill()
