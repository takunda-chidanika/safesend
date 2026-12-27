from datetime import UTC, datetime

from app.domain.refused_event import RefusedEvent
from app.messaging.confirmed_producer import ConfirmedProducer

# The headers make a copy larger than the event was. The dead letter topics accept the same size.
MAX_COPY_BYTES = 2 * 1024 * 1024


class KafkaDeadLetterPublisher:
    def __init__(self, kafka: ConfirmedProducer, topic: str) -> None:
        self._kafka = kafka
        self._topic = topic

    async def publish(self, event: RefusedEvent) -> None:
        async with self._kafka.connected() as producer:
            # A batch of one, because send_and_wait() refuses an event that has neither a key nor a value.
            batch = producer.create_batch()
            batch.append(key=event.key, value=event.value, timestamp=None, headers=_headers(event))
            # The topic has one partition. The first "await" hands the batch over, the second waits for Kafka.
            confirmation = await producer.send_batch(batch, self._topic, partition=0)
            await confirmation


def _headers(event: RefusedEvent) -> list[tuple[str, bytes]]:
    """Where the event was and why it was refused. Never an error text, because that can repeat the event."""
    headers = {
        "safesend-original-topic": event.topic,
        "safesend-original-partition": str(event.partition),
        "safesend-original-offset": str(event.offset),
        "safesend-reason": event.reason,
        "safesend-set-aside-at": datetime.now(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z"),
    }
    return [(name, text.encode()) for name, text in headers.items()]
