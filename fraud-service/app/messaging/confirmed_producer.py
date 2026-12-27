import asyncio
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from aiokafka import AIOKafkaProducer

from app.messaging.client_stopper import stop_client

PUBLISH_SECONDS = 15
# What aiokafka allows without this setting.
NORMAL_REQUEST_BYTES = 1024 * 1024


class ConfirmedProducer:
    """A Kafka producer that connects when it is first needed, and again after a failure."""

    def __init__(self, bootstrap_servers: str, max_request_bytes: int = NORMAL_REQUEST_BYTES) -> None:
        self._bootstrap_servers = bootstrap_servers
        self._max_request_bytes = max_request_bytes
        self._producer: AIOKafkaProducer | None = None

    @asynccontextmanager
    async def connected(self) -> AsyncIterator[AIOKafkaProducer]:
        """Send inside the "async with" block, and wait there for Kafka to confirm."""
        try:
            # An idempotent producer retries without end, so the time limit has to be ours.
            async with asyncio.timeout(PUBLISH_SECONDS):
                if self._producer is None:
                    self._producer = AIOKafkaProducer(
                        bootstrap_servers=self._bootstrap_servers, acks="all", enable_idempotence=True,
                        max_request_size=self._max_request_bytes)
                    await self._producer.start()
                yield self._producer
        except Exception:
            # Some errors break a producer for good, so the next attempt gets a new one. The old one may still send
            # its event later. That is only a repeat, which consumers ignore.
            await self.stop()
            raise

    async def stop(self) -> None:
        producer, self._producer = self._producer, None
        if producer is not None:
            await stop_client(producer)
