"""Runs the service with its web server, and calls it over a real connection."""
import asyncio
import http.client
import json
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from dataclasses import dataclass
from typing import Any

import uvicorn
from fastapi import FastAPI

from app.config.settings import Settings
from app.main import create_app
from tests.conftest import free_port
from tests.world import eventually

COMPARISON = "/api/fraud/comparison"
SUMMARIES = "/api/fraud/summaries"


@dataclass(frozen=True)
class Answer:
    status: int
    headers: http.client.HTTPMessage
    text: str

    @property
    def json(self) -> Any:
        return json.loads(self.text)


@dataclass(frozen=True)
class Web:
    app: FastAPI
    port: int

    async def call(self, path: str = COMPARISON, method: str = "GET", token: str | None = None,
                   body: bytes | None = None, **headers: str) -> Answer:
        if token is not None:
            headers["Authorization"] = f"Bearer {token}"
        return await asyncio.to_thread(self._call, method, path, headers, body)

    def _call(self, method: str, path: str, headers: dict[str, str], body: bytes | None) -> Answer:
        connection = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20)
        try:
            connection.request(method, path, body, headers)
            response = connection.getresponse()
            return Answer(response.status, response.headers, response.read().decode())
        finally:
            connection.close()


@asynccontextmanager
async def serving(settings: Settings) -> AsyncIterator[Web]:
    app, port = create_app(settings), free_port()
    server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, access_log=False, log_config=None))
    task = asyncio.create_task(server.serve())

    async def started() -> bool:
        assert not task.done(), "The service did not start"
        return server.started

    await eventually(started)
    try:
        yield Web(app, port)
    finally:
        server.should_exit = True
        await task
