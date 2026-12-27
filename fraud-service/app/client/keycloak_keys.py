import asyncio
import logging
import time
from concurrent.futures import ThreadPoolExecutor

from jwt import PyJWK, PyJWKClient, PyJWTError

from app.domain.errors import TokenCheckUnavailable

# Keycloak is asked again when the keys are older than this.
FRESH_SECONDS = 5 * 60
# While Keycloak is down, known keys stay in use for this long. Its last tokens expire long before. As in Java.
KEEP_SECONDS = 55 * 60
# After each question, so invented key names cannot cause many. A real new key works after at most this time.
PAUSE_SECONDS = 5
# How long a request waits for the keys. Together with the comparison this stays below the 10 seconds of the gateway.
WAIT_SECONDS = 2
# For each step of the call itself, such as connecting.
STEP_SECONDS = 2

log = logging.getLogger(__name__)


class KeycloakKeys:
    """The public keys that Keycloak signs tokens with.

    PyJWT fetches and reads the keys, but its own cache does not fit here: it blocks while it waits, and it forgets
    known keys when Keycloak is down. So one thread of our own does the waiting, and the rest of the service goes on.
    """

    def __init__(self, url: str) -> None:
        self._client = PyJWKClient(url, cache_jwk_set=False, timeout=STEP_SECONDS)
        # Not asyncio's shared threads. Looking up the address of Kafka or PostgreSQL needs those.
        self._thread = ThreadPoolExecutor(max_workers=1, thread_name_prefix="keycloak-keys")
        self._keys: dict[str, PyJWK] = {}
        self._fetched_at = float("-inf")
        self._question: asyncio.Task[None] | None = None
        self._next_question_at = float("-inf")
        # True until Keycloak has answered the latest question.
        self._unanswered = True

    async def find(self, key_id: str) -> PyJWK | None:
        """None means that Keycloak has no such key."""
        if key_id not in self._keys or self._age() > FRESH_SECONDS:
            await self._ask()
        key = self._keys.get(key_id) if self._age() <= KEEP_SECONDS else None
        if key is None and self._unanswered:
            raise TokenCheckUnavailable
        return key

    def close(self) -> None:
        """Does not wait for a call that hangs."""
        if self._question is not None:
            self._question.cancel()
        self._thread.shutdown(wait=False, cancel_futures=True)

    def _age(self) -> float:
        return time.monotonic() - self._fetched_at

    async def _ask(self) -> None:
        """Everyone who needs the keys at the same time waits for the same question."""
        if self._question is None and time.monotonic() >= self._next_question_at:
            self._question = asyncio.create_task(self._fetch())
        if self._question is not None:
            # Unlike wait_for(), wait() leaves the question running when the time is up or the caller goes away.
            await asyncio.wait({self._question}, timeout=WAIT_SECONDS)

    async def _fetch(self) -> None:
        self._unanswered = True
        try:
            keys = await asyncio.get_running_loop().run_in_executor(self._thread, self._client.get_signing_keys)
        # ValueError is an answer that is not JSON.
        except (PyJWTError, OSError, ValueError) as error:
            log.warning("Keycloak's keys cannot be fetched: %s", type(error).__name__)
        else:
            self._keys = {key.key_id: key for key in keys if key.key_id is not None}
            self._fetched_at = time.monotonic()
            self._unanswered = False
        finally:
            self._next_question_at = time.monotonic() + PAUSE_SECONDS
            self._question = None
