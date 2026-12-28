"""Stands in for the AI provider on localhost, so no test makes a real call or needs a key."""
import json
import threading
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass, field
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from app.domain.ai_prompt import prompt_input
from app.domain.case_summary import CaseFacts

# Not a key of any provider.
KEY = "dummy-key-marker"


@dataclass(frozen=True)
class Reply:
    body: bytes = b""
    status: int = 200
    hangs: bool = False


@dataclass(frozen=True)
class Received:
    path: str
    headers: dict[str, str]
    body: bytes


def good_text(facts: CaseFacts, **changes: Any) -> str:
    """An answer that passes every check, made from what is sent. A change replaces one of its parts."""
    sent = json.loads(prompt_input(facts))
    return json.dumps({
        "whatHappened": f"A payment of {sent['amount']} USD was held for review.",
        "reasons": sent["reasons"], "whatToCheck": ["Does the sender know this recipient?"]} | changes)


def answered(text: str, **changes: Any) -> Reply:
    """The JSON that the provider's documentation describes. It has never been compared with a real answer."""
    return message({"type": "output_text", "text": text, "annotations": []}, **changes)


def message(content: dict[str, Any], **changes: Any) -> Reply:
    return Reply(json.dumps({
        "id": "resp_1", "object": "response", "created_at": 1, "status": "completed", "model": "gpt-6.2-sol",
        "output": [{"type": "reasoning", "id": "rs_1", "summary": []},
                   {"type": "message", "id": "msg_1", "role": "assistant", "status": "completed",
                    "content": [content]}],
        "usage": {"input_tokens": 700, "output_tokens": 200, "total_tokens": 900,
                  "input_tokens_details": {"cached_tokens": 0, "cache_write_tokens": 0},
                  "output_tokens_details": {"reasoning_tokens": 50}},
        "parallel_tool_calls": True, "tool_choice": "auto", "tools": []} | changes).encode())


def error(status: int, text: str = "secret-marker") -> Reply:
    return Reply(json.dumps({"error": {"message": text, "type": "error", "code": "code"}}).encode(), status)


@dataclass
class AiServer:
    port: int = 0
    # The first is used first, and the last one is repeated.
    replies: list[Reply] = field(default_factory=list)
    received: list[Received] = field(default_factory=list)
    closed: threading.Event = field(default_factory=threading.Event)

    @property
    def address(self) -> str:
        return f"http://127.0.0.1:{self.port}/v1"


@contextmanager
def local_ai(*replies: Reply) -> Iterator[AiServer]:
    ai = AiServer(replies=list(replies))

    class Handler(BaseHTTPRequestHandler):
        def do_POST(self) -> None:
            body = self.rfile.read(int(self.headers["Content-Length"]))
            ai.received.append(Received(self.path, {k.lower(): v for k, v in self.headers.items()}, body))
            reply = ai.replies.pop(0) if len(ai.replies) > 1 else ai.replies[0]
            if reply.hangs:
                ai.closed.wait(30)
                return
            self.send_response(reply.status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(reply.body)))
            self.end_headers()
            self.wfile.write(reply.body)

        def log_message(self, *_: object) -> None:
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.daemon_threads = True
    ai.port = server.server_port
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        yield ai
    finally:
        ai.closed.set()
        server.shutdown()
        server.server_close()
