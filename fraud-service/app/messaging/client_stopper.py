import asyncio
import logging

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer

log = logging.getLogger(__name__)

# asyncio keeps only a weak reference to a task, so without this set one could disappear while it runs.
_stopping: set[asyncio.Task[None]] = set()


async def stop_client(client: AIOKafkaConsumer | AIOKafkaProducer, seconds: float = 2) -> None:
    """Stops a client, but does not wait for a Kafka that is gone.

    aiokafka's stop() can wait for Kafka without end. Cancelling it would leave half a client behind, which could keep
    its partitions. So it goes on in the background, and finishes when Kafka is back.
    """
    task = asyncio.create_task(client.stop())
    _stopping.add(task)
    task.add_done_callback(_stopped)
    await asyncio.wait({task}, timeout=seconds)


def _stopped(task: asyncio.Task[None]) -> None:
    _stopping.discard(task)
    if not task.cancelled() and (error := task.exception()):
        log.warning("A Kafka client did not stop cleanly: %s", type(error).__name__)
