"""What a test can do with the real Kafka and PostgreSQL around the service."""
import asyncio
import json
import time
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Any

import asyncpg
from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, ConsumerRecord, TopicPartition
from aiokafka.admin import AIOKafkaAdminClient, NewTopic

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
    # Reads the topics that the service writes to.
    output: AIOKafkaConsumer
    admin: AIOKafkaAdminClient

    def __post_init__(self) -> None:
        self._written: list[ConsumerRecord] = []

    async def create_topics_if_missing(self, *names: str) -> None:
        """For the real names, which are the same in every test."""
        missing = set(names) - set(await self.admin.list_topics())
        await self.admin.create_topics([NewTopic(name, 1, 1) for name in missing])

    async def send(self, event: dict[str, Any] | bytes | None, partition: int = 0, key: bytes | None = b"key") -> int:
        value = encode(event) if isinstance(event, dict) else event
        # As a batch, because send() refuses an event with neither key nor value. Another program can send one.
        batch = self.producer.create_batch()
        batch.append(key=key, value=value, timestamp=None)
        sent = await (await self.producer.send_batch(batch, self.settings.requested_topic, partition=partition))
        return sent.offset

    async def _written_to(self, topic: str) -> list[ConsumerRecord]:
        """Every event so far. Reads up to the end, so an empty list means that there is really nothing."""
        for partition, end in (await self.output.end_offsets(list(self.output.assignment()))).items():
            while await self.output.position(partition) < end:
                for records in (await self.output.getmany(timeout_ms=100)).values():
                    self._written += records
        return [record for record in self._written if record.topic == topic]

    async def published(self) -> list[ConsumerRecord]:
        return await self._written_to(self.settings.scored_topic)

    async def copies(self) -> list[ConsumerRecord]:
        """The events that were set aside."""
        return await self._written_to(self.settings.dead_letter_topic)

    async def refusals(self) -> list[asyncpg.Record]:
        """The audit entries of refused events. The service may not have created its tables yet."""
        if await self.database.fetchval("SELECT to_regclass('audit_log')") is None:
            return []
        return await self.database.fetch("SELECT * FROM audit_log WHERE outcome = 'REFUSED' ORDER BY id")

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
