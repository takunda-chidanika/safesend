"""What a test can do with the real Kafka and PostgreSQL around the service."""
import asyncio
import json
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

import asyncpg
from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, ConsumerRecord, TopicPartition
from aiokafka.admin import AIOKafkaAdminClient

from app.config.settings import Settings
from tests.events import encode

PARTITIONS = 3


async def eventually[T](check: Callable[[], Awaitable[T]], seconds: float = 20) -> T:
    """Repeats the check until it returns something true."""
    deadline = time.monotonic() + seconds
    while True:
        result = await check()
        if result:
            return result
        assert time.monotonic() < deadline, "It did not happen in time"
        await asyncio.sleep(0.05)


@dataclass
class World:
    settings: Settings
    database: asyncpg.Pool
    producer: AIOKafkaProducer
    scored: AIOKafkaConsumer
    admin: AIOKafkaAdminClient

    def __post_init__(self) -> None:
        self._published: list[ConsumerRecord] = []

    async def send(self, event: dict[str, Any] | bytes | None, partition: int = 0) -> int:
        value = encode(event) if isinstance(event, dict) else event
        sent = await self.producer.send_and_wait(self.settings.requested_topic, value, b"key", partition)
        return sent.offset

    async def published(self) -> list[ConsumerRecord]:
        """Every scored event so far. Reads up to the end, so an empty list means that there is really nothing."""
        for partition, end in (await self.scored.end_offsets(list(self.scored.assignment()))).items():
            while await self.scored.position(partition) < end:
                for records in (await self.scored.getmany(timeout_ms=100)).values():
                    self._published += records
        return list(self._published)

    async def published_for(self, event: dict[str, Any]) -> list[str]:
        """The exact texts published about one transfer."""
        transfer_id = event["data"]["transferId"]
        return [r.value.decode() for r in await self.published()
                if json.loads(r.value)["data"]["transferId"] == transfer_id]

    async def wait_for(self, event: dict[str, Any], count: int = 1) -> list[str]:
        async def enough() -> list[str]:
            texts = await self.published_for(event)
            return texts if len(texts) >= count else []

        return await eventually(enough)

    async def committed(self, partition: int = 0) -> int | None:
        offsets = await self.admin.list_consumer_group_offsets(self.settings.consumer_group)
        saved = offsets.get(TopicPartition(self.settings.requested_topic, partition))
        return saved.offset if saved else None

    async def wait_until_committed(self, offset: int, partition: int = 0) -> None:
        async def reached() -> bool:
            return await self.committed(partition) == offset

        await eventually(reached)

    async def decisions(self) -> int:
        """How many are saved. The service may not have created its tables yet."""
        if await self.database.fetchval("SELECT to_regclass('decisions')") is None:
            return 0
        return await self.database.fetchval("SELECT count(*) FROM decisions")

    async def audit(self, event: dict[str, Any]) -> list[str]:
        rows = await self.database.fetch(
            "SELECT outcome FROM audit_log WHERE entity_id = $1::text::uuid ORDER BY id", event["data"]["transferId"])
        return [row["outcome"] for row in rows]
