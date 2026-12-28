"""The one class that talks to the AI provider, against a stand-in on localhost."""
import ast
import asyncio
import hashlib
import json
import logging
import os
import platform
import subprocess
import sys
from collections.abc import AsyncIterator, Iterator
from contextlib import asynccontextmanager
from pathlib import Path

import openai
import pytest

from app.client import openai_model
from app.client.openai_model import OpenAiModel
from app.config.logs import configure_logging
from app.domain.ai_answer import ModelAnswer
from app.domain.ai_prompt import ANSWER_SCHEMA, INSTRUCTIONS, PROMPT_VERSION, prompt_input
from app.enums.ai_result import AiResult
from app.service.impl.ai_summary_writer import ask_and_check
from tests.ai_server import KEY, AiServer, Reply, answered, error, local_ai, message
from tests.conftest import free_port
from tests.test_ai_answer import FACTS

SERVICE = Path(__file__).resolve().parents[1]


@pytest.fixture
def ai() -> Iterator[AiServer]:
    with local_ai(answered("the text")) as server:
        yield server


@asynccontextmanager
async def model(address: str) -> AsyncIterator[OpenAiModel]:
    made = OpenAiModel(KEY, address)
    try:
        yield made
    finally:
        await made.close()


async def ask(ai: AiServer) -> ModelAnswer:
    async with model(ai.address) as asked:
        return await asked.ask(prompt_input(FACTS))


async def test_exactly_this_leaves_the_service(ai: AiServer, monkeypatch: pytest.MonkeyPatch):
    # Settings that the library would read by itself. None of them may change where the data goes.
    monkeypatch.setenv("OPENAI_BASE_URL", "http://127.0.0.1:1")
    for name in ("HTTP_PROXY", "ALL_PROXY"):
        monkeypatch.setenv(name, "http://127.0.0.1:1")
    for name in ("OPENAI_API_KEY", "OPENAI_ADMIN_KEY", "OPENAI_ORG_ID", "OPENAI_PROJECT_ID", "OPENAI_WEBHOOK_SECRET"):
        monkeypatch.setenv(name, "other-marker")
    monkeypatch.setenv(
        "OPENAI_CUSTOM_HEADERS",
        "Authorization: Bearer other\nX-Marker: x\nOpenAI-Organization: other\nUser-Agent: other")

    answer = await ask(ai)

    assert answer == ModelAnswer(None, "the text", 700, 200)
    [request] = ai.received
    assert request.path == "/v1/responses"
    assert json.loads(request.body) == {
        "model": "gpt-6.2-sol", "instructions": INSTRUCTIONS, "input": prompt_input(FACTS), "store": False,
        "max_output_tokens": 4000, "reasoning": {"effort": "low"},
        "text": {"format": {
            "type": "json_schema", "name": "case_summary", "strict": True, "schema": ANSWER_SCHEMA}}}
    assert request.headers == {
        "host": f"127.0.0.1:{ai.port}", "authorization": f"Bearer {KEY}", "accept": "application/json",
        "content-type": "application/json", "content-length": str(len(request.body)),
        "accept-encoding": "gzip, deflate", "connection": "keep-alive",
        # The library adds these. They describe the software and the computer's type, never a person or a payment.
        "user-agent": f"AsyncOpenAI/Python {openai.__version__}", "x-stainless-lang": "python",
        "x-stainless-package-version": openai.__version__, "x-stainless-os": platform.system(),
        "x-stainless-arch": request.headers["x-stainless-arch"], "x-stainless-runtime": "CPython",
        "x-stainless-runtime-version": platform.python_version(), "x-stainless-async": "async:asyncio",
        "x-stainless-retry-count": "0", "x-stainless-read-timeout": "20"}


def test_the_real_address_is_fixed():
    assert openai_model.ADDRESS == "https://api.openai.com/v1"


def test_a_new_prompt_needs_a_new_version():
    """If this fails, you changed the prompt: raise PROMPT_VERSION, run evaluation/, and only then change the hash."""
    prompt = f"{openai_model.MODEL} {INSTRUCTIONS} {json.dumps(ANSWER_SCHEMA)}"

    assert (PROMPT_VERSION, hashlib.sha256(prompt.encode()).hexdigest()[:16]) == ("1", "65ebf6f70fafef69")


def test_the_schema_is_strict():
    """Strict mode needs every property in "required", and no others."""
    def check(schema: dict) -> None:
        if schema["type"] == "object":
            assert schema["additionalProperties"] is False
            assert schema["required"] == list(schema["properties"])
            for part in schema["properties"].values():
                check(part)
        if schema["type"] == "array":
            check(schema["items"])

    check(ANSWER_SCHEMA)


CUT_OFF = {"status": "incomplete", "incomplete_details": {"reason": "max_output_tokens"}}
FILTERED = {"status": "incomplete", "incomplete_details": {"reason": "content_filter"}}


@pytest.mark.parametrize(("reply", "result", "text"), [
    (message({"type": "refusal", "refusal": "I cannot help"}), AiResult.REFUSED, "I cannot help"),
    (answered("half a te", **CUT_OFF), AiResult.CUT_OFF, "half a te"),
    (answered("half a te", **FILTERED), AiResult.REFUSED, "half a te"),
    (answered("", output=[]), AiResult.EMPTY, ""), (answered(""), AiResult.EMPTY, ""),
    (answered("text", status="failed"), AiResult.PROVIDER_ERROR, "text"),
], ids=["refused", "cut off", "filtered", "no output", "empty text", "failed"])
async def test_an_answer_that_is_not_complete(ai: AiServer, reply: Reply, result: AiResult, text: str):
    ai.replies = [reply]

    answer = await ask(ai)

    assert (answer.problem, answer.text) == (result, text)
    assert len(ai.received) == 1


@pytest.mark.parametrize(("reply", "result", "calls"), [
    (error(401), AiResult.KEY_REFUSED, 1), (error(403), AiResult.KEY_REFUSED, 1),
    (error(400), AiResult.PROVIDER_ERROR, 1), (error(429), AiResult.LIMIT_REACHED, 2),
    (error(500), AiResult.PROVIDER_ERROR, 2), (Reply(b"", 302), AiResult.PROVIDER_ERROR, 1),
])
async def test_an_error_of_the_provider(ai: AiServer, reply: Reply, result: AiResult, calls: int):
    ai.replies = [reply]

    # The text of an error is not kept: for a wrong key it can repeat a part of the key.
    assert await ask(ai) == ModelAnswer(result)
    assert len(ai.received) == calls


async def test_an_error_and_then_success(ai: AiServer):
    ai.replies.insert(0, error(500))

    assert (await ask(ai)).text == "the text"
    assert len(ai.received) == 2


async def test_no_connection():
    async with model(f"http://127.0.0.1:{free_port()}/v1") as unreachable:
        assert await unreachable.ask("{}") == ModelAnswer(AiResult.NO_CONNECTION)


@pytest.mark.parametrize("key", [KEY, f"{KEY}\n", f"{KEY}\u20ac"])
async def test_neither_the_key_nor_the_data_is_logged(ai: AiServer, caplog: pytest.LogCaptureFixture, key: str):
    # As in the service, but with our own level at DEBUG. The levels of the libraries must not follow it: httpcore2
    # would log a key that has a line break at its end.
    configure_logging()
    with caplog.at_level(logging.DEBUG):
        for reply in (answered("answer-marker"), error(401, f"Incorrect key: {KEY}"), error(500)):
            ai.replies = [reply]
            asked = OpenAiModel(key, ai.address)
            # Through the caller, because an unexpected error is raised and must not reach the log with its text.
            await ask_and_check(asked, FACTS, asyncio.get_running_loop().time() + 20)
            await asked.close()

    for secret in (KEY, "4600.00", "answer-marker", "secret-marker", INSTRUCTIONS[:30]):
        assert secret not in caplog.text
    assert KEY not in repr(asked)


def test_the_library_stays_quiet():
    configure_logging()
    for name in ("openai", "httpx2", "httpcore2"):
        assert logging.getLogger(name).getEffectiveLevel() >= logging.WARNING


@pytest.mark.parametrize(("key", "loaded"), [("None", "False"), ("'dummy'", "True")])
def test_the_library_is_loaded_only_when_the_ai_is_on(key: str, loaded: str):
    code = ("import sys; from app.config.settings import Settings; from app.enums.mode import Mode; "
            "from app.main import create_app; "
            f"create_app(Settings(Mode.SHADOW, 'h', 1, 'n', 'u', 'p', 'k', 'i', 'http://k', openai_api_key={key})); "
            "print('openai' in sys.modules, 'httpx2' in sys.modules)")
    done = subprocess.run([sys.executable, "-c", code], cwd=SERVICE, env={"PATH": os.environ["PATH"]},
                          capture_output=True, text=True, timeout=60)

    assert done.stdout.split() == [loaded, loaded], done.stderr


def test_only_the_client_knows_the_library():
    for path in (SERVICE / "app").rglob("*.py"):
        for node in ast.walk(ast.parse(path.read_text(encoding="utf-8"))):
            names = [alias.name for alias in node.names] if isinstance(node, ast.Import) else (
                [node.module or ""] if isinstance(node, ast.ImportFrom) else [])
            for name in names:
                assert name.split(".")[0] not in ("openai", "httpx2") or path.parent.name == "client", path
