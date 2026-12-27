"""Lists and replays events that were set aside. Run by dead-letters.sh, in the image of the fraud service.

Keys and values stay bytes from Kafka to Kafka: nothing decodes, prints or logs them.
"""
import asyncio
import gc
import hashlib
import os
import re
import sys
from collections import Counter
from dataclasses import dataclass

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, ConsumerRecord, TopicPartition
from aiokafka.errors import KafkaError

SERVICES = ("wallet", "cases", "fraud")
TOPICS = ("transfer.requested", "transfer.scored", "case.resolved")
PREFIX = "safesend-"
# What each header may contain. Anything else is neither used nor printed.
HEADERS = {
    "original-topic": "|".join(map(re.escape, TOPICS)),
    "original-partition": "[0-9]{1,10}",
    "original-offset": "[0-9]{1,19}",
    "reason": "[A-Z_]{1,50}",
    "set-aside-at": r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z",
}
BROKER = os.environ["KAFKA_BOOTSTRAP_SERVERS"]
SECONDS = 30
# More than the original topics take, so that Kafka decides what is too large, and not the library with its estimate.
MAX_BYTES = 2097152
USAGE = """Usage: dead-letters.sh list [wallet|cases|fraud]
       dead-letters.sh replay <wallet|cases|fraud> <topic>/<partition>/<offset>
       dead-letters.sh replay <wallet|cases|fraud> --all"""


@dataclass
class Letter:
    offset: int  # In the topic of the service that set it aside.
    details: dict[str, str] | None  # None if a safesend header is missing, repeated or not as agreed.
    content: bytes  # A hash of the topic, the key, the value and the event's own headers, to recognise the same event.

    @property
    def topic(self) -> str:
        return self.details["original-topic"]

    @property
    def position(self) -> str:
        return "/".join(self.details[name] for name in ("original-topic", "original-partition", "original-offset"))


def read_details(headers: tuple) -> dict[str, str] | None:
    details = {}
    for name, pattern in HEADERS.items():
        found = [value for header, value in headers if header == PREFIX + name]
        text = found[0].decode("ascii", "replace") if len(found) == 1 and found[0] is not None else ""
        if not re.fullmatch(pattern, text):
            return None
        details[name] = text
    return details


def own_headers(record: ConsumerRecord) -> list:
    return [header for header in record.headers if not header[0].startswith(PREFIX)]


def read_letter(record: ConsumerRecord) -> Letter:
    details = read_details(record.headers)
    content = repr((details and details["original-topic"], record.key, record.value, own_headers(record)))
    return Letter(record.offset, details, hashlib.sha256(content.encode()).digest())


def open_consumer() -> AIOKafkaConsumer:
    # No consumer group, so reading leaves no trace.
    return AIOKafkaConsumer(bootstrap_servers=BROKER, enable_auto_commit=False, auto_offset_reset="earliest")


async def read(consumer: AIOKafkaConsumer, partition: TopicPartition) -> list[Letter]:
    """Everything that is there at this moment, without keys and values: they can be large, and memory is small."""
    letters = []
    async with asyncio.timeout(SECONDS):
        if partition.topic not in await consumer.topics():
            sys.exit(f"The topic {partition.topic} does not exist yet. Start Kafka again to create it.")
        start = (await consumer.beginning_offsets([partition]))[partition]
        end = (await consumer.end_offsets([partition]))[partition]
    # Together and without waiting in between. Otherwise the library may first go to the end by itself, and the list
    # would look empty.
    consumer.assign([partition])
    consumer.seek(partition, start)
    while True:
        async with asyncio.timeout(SECONDS):
            if await consumer.position(partition) >= end:
                return letters
            records = await consumer.getmany(partition, timeout_ms=1000)
        letters += [read_letter(record) for record in records.get(partition, []) if record.offset < end]


def different(letters: list[Letter]) -> list[Letter]:
    """The first of each event, in order. One can be there twice: as a second copy, or set aside again after a replay."""
    first = {}
    for letter in letters:
        first.setdefault(letter.content, letter)
    return list(first.values())


def counts(names) -> str:
    return ", ".join(f"{name} {count}" for name, count in sorted(Counter(names).items()))


async def show(service: str) -> None:
    partition = TopicPartition(f"{service}.dead-letter", 0)
    async with open_consumer() as consumer:
        letters = await read(consumer, partition)
    usable = [letter for letter in letters if letter.details]
    print(f"== {service}: {len(letters)} set aside, {len(different(usable))} different")
    seen = set()
    for letter in letters:
        if not letter.details:
            print(f"{partition.topic}/0/{letter.offset}  UNUSABLE HEADERS, cannot be replayed")
            continue
        repeat = "  (same event as one above)" if letter.content in seen else ""
        seen.add(letter.content)
        print(f"{letter.position}  {letter.details['reason']}  {letter.details['set-aside-at']}{repeat}")
    if usable:
        print(f"Reasons: {counts(letter.details['reason'] for letter in usable)}")


async def send(consumer: AIOKafkaConsumer, producer: AIOKafkaProducer, partition: TopicPartition, letter: Letter) -> str:
    async with asyncio.timeout(SECONDS):
        consumer.seek(partition, letter.offset)
        record = await consumer.getone(partition)
        if read_letter(record) != letter:
            raise LookupError  # Kafka has deleted it since it was listed.
        headers = own_headers(record)
        if record.key is None and record.value is None:
            # The library's send() refuses this, but a batch takes it. Without a key any partition is right.
            batch = producer.create_batch()
            batch.append(key=None, value=None, timestamp=None, headers=headers)
            sent = await (await producer.send_batch(batch, letter.topic, partition=0))
        else:
            # Chooses the partition from the key in the same way as the Java services.
            sent = await producer.send_and_wait(letter.topic, record.value, record.key, headers=headers)
    return f"{sent.topic}/{sent.partition}/{sent.offset}"


async def replay(service: str, wanted: str) -> int:
    partition = TopicPartition(f"{service}.dead-letter", 0)
    async with open_consumer() as consumer:
        letters = await read(consumer, partition)
        usable = [letter for letter in letters if letter.details]
        chosen = different([letter for letter in usable if wanted in ("--all", letter.position)])
        unusable = len(letters) - len(usable) if wanted == "--all" else 0
        if unusable:
            print(f"Cannot be replayed, because of unusable headers: {unusable}. 'list' shows them.")
        if not chosen:
            where = "" if wanted == "--all" else f" at {wanted}"
            print(f"Nothing to send: {service} has set aside no usable event{where}.")
            return 1 if unusable or where else 0
        if wanted == "--all":
            print(f"Will send back {len(chosen)}: {counts(letter.topic for letter in chosen)}.")
            print(f"Repeats left out: {len(usable) - len(chosen)}. Every service that reads these topics gets the events.")
            print("Was the cause repaired? Type yes to send:", flush=True)
            if (await asyncio.to_thread(sys.stdin.readline)).strip() != "yes":
                print("Nothing was sent.")
                return 1

        failed = 0
        # One at a time and in order, so that the events of one sender stay in order.
        async with AIOKafkaProducer(bootstrap_servers=BROKER, acks="all", max_request_size=MAX_BYTES) as producer:
            for number, letter in enumerate(chosen):
                if number % 20 == 0:
                    # The library keeps events it has handled until Python looks for such leftovers. Python goes by
                    # their number and not their size, so about 100 large ones would fill the memory first.
                    gc.collect()
                try:
                    sent = await send(consumer, producer, partition, letter)
                    print(f"sent {letter.position} again, as {sent}", flush=True)
                except (KafkaError, TimeoutError, LookupError) as error:
                    failed += 1
                    # Only the kind of error, because its text could repeat content.
                    print(f"FAIL {letter.position}: {type(error).__name__}. It was not sent.", flush=True)
    print(f"{len(chosen) - failed} sent, {failed} failed.")
    return 1 if failed or unusable else 0


async def main(arguments: list[str]) -> int:
    position = rf"({HEADERS['original-topic']})/[0-9]{{1,10}}/[0-9]{{1,19}}"
    match arguments:
        case ["list"]:
            for service in SERVICES:
                await show(service)
        case ["list", service] if service in SERVICES:
            await show(service)
        case ["replay", service, wanted] if service in SERVICES and (wanted == "--all" or re.fullmatch(position, wanted)):
            return await replay(service, wanted)
        case _:
            print(USAGE, file=sys.stderr)
            return 2
    return 0


try:
    sys.exit(asyncio.run(main(sys.argv[1:])))
except (KafkaError, TimeoutError) as problem:
    sys.exit(f"Kafka did not answer as expected: {type(problem).__name__}")
