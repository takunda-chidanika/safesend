"""Signs tokens like Keycloak, with a throwaway key, and serves the public half. So tests can also make bad tokens."""
import base64
import hashlib
import hmac
import json
import threading
import time
from collections.abc import Iterator
from contextlib import contextmanager
from enum import Enum, auto
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from uuid import UUID, uuid4

import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat
from jwt.algorithms import RSAAlgorithm

# Nothing listens here during the tests, which proves that the service never asks this address.
ISSUER = "http://localhost:8080/auth/realms/safesend"
KEY_ID = "current-key"


class State(Enum):
    UP = auto()
    FAILING = auto()
    HANGING = auto()
    NO_JSON = auto()
    NO_KEYS = auto()


def new_key(bits: int = 2048) -> rsa.RSAPrivateKey:
    return rsa.generate_private_key(public_exponent=65537, key_size=bits)


def claims(*roles: str, user: UUID | None = None, **changes: Any) -> dict[str, Any]:
    """A valid set of claims. A change to None removes that claim."""
    now = int(time.time())
    result = {"iss": ISSUER, "aud": "safesend-api", "sub": str(user or uuid4()), "iat": now, "exp": now + 300,
              "realm_access": {"roles": list(roles)}} | changes
    return {name: value for name, value in result.items() if value is not None}


class LocalKeycloak:
    def __init__(self) -> None:
        self.state = State.UP
        # How often the service asked for the keys.
        self.requests = 0
        self.key = new_key()
        self.key_id = KEY_ID
        # What the key says that it is for.
        self.algorithm = "RS256"
        self._closed = threading.Event()
        keycloak = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:
                keycloak._answer(self)

            def log_message(self, *_: object) -> None:
                pass

        self._server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._server.daemon_threads = True
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    @property
    def keys_url(self) -> str:
        return f"http://127.0.0.1:{self._server.server_port}/certs"

    def change_key(self, key_id: str) -> None:
        """Signs with a new key from now on, and no longer serves the old one."""
        self.key, self.key_id = new_key(), key_id

    def sign(self, content: dict[str, Any], algorithm: str = "RS256", key: Any = None, **headers: Any) -> str:
        return jwt.encode(content, key or self.key, algorithm, headers={"kid": self.key_id} | headers)

    def token(self, *roles: str, user: UUID | None = None) -> str:
        return self.sign(claims(*roles, user=user))

    def unsigned(self, content: dict[str, Any]) -> str:
        return f"{_part({'alg': 'none', 'typ': 'JWT', 'kid': self.key_id})}.{_part(content)}."

    def without_key_name(self, content: dict[str, Any]) -> str:
        return jwt.encode(content, self.key, "RS256")

    def signed_with_the_public_key(self, content: dict[str, Any]) -> str:
        """Uses the public key as a shared secret, which everyone can do. PyJWT refuses to make such a token."""
        secret = self.key.public_key().public_bytes(Encoding.PEM, PublicFormat.SubjectPublicKeyInfo)
        start = f"{_part({'alg': 'HS256', 'typ': 'JWT', 'kid': self.key_id})}.{_part(content)}"
        return f"{start}.{_base64(hmac.digest(secret, start.encode(), hashlib.sha256))}"

    def close(self) -> None:
        self._closed.set()
        self._server.shutdown()
        self._server.server_close()

    def _answer(self, request: BaseHTTPRequestHandler) -> None:
        self.requests += 1
        state = self.state
        if state is State.HANGING:
            self._closed.wait()
            return
        signing = RSAAlgorithm.to_jwk(self.key.public_key(), as_dict=True) | {
            "kid": self.key_id, "use": "sig", "alg": self.algorithm}
        # Keycloak also serves a key for encryption. No token may be signed with it.
        encryption = signing | {"kid": "encryption-key", "use": "enc"}
        body = {State.NO_JSON: b"<html>", State.NO_KEYS: b'{"keys": []}'}.get(
            state, json.dumps({"keys": [encryption, signing]}).encode())
        request.send_response(500 if state is State.FAILING else 200)
        request.send_header("Content-Length", str(len(body)))
        request.end_headers()
        request.wfile.write(body)


def _base64(content: bytes) -> str:
    return base64.urlsafe_b64encode(content).rstrip(b"=").decode()


def _part(content: dict[str, Any]) -> str:
    return _base64(json.dumps(content).encode())


@contextmanager
def local_keycloak() -> Iterator[LocalKeycloak]:
    keycloak = LocalKeycloak()
    try:
        yield keycloak
    finally:
        keycloak.close()
