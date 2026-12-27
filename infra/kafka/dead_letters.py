"""Lists and replays events that were set aside. Run by dead-letters.sh, in the image of the fraud service.

Keys and values stay bytes from Kafka to Kafka: nothing decodes, prints or logs them.
"""
import asyncio
import gc
import hashlib
import logging
import os
import re
import sys
import time
from collections import Counter
from dataclasses import dataclass

from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, ConsumerRecord, TopicPartition
from aiokafka.errors import KafkaError

# The topics that each service reads. It can have set aside nothing else.
SERVICES = {
    "wallet": ("transfer.scored", "case.resolved"),
    "cases": ("transfer.scored",),
    "fraud": ("transfer.requested",),
}
# What each header may contain. Anything else is neither used nor printed.
HEADERS = {
    "safesend-original-topic": r"[a-z]+\.[a-z]+",  # And one of the topics above.
    "safesend-original-partition": "0|[1-9][0-9]{0,9}",
    "safesend-original-offset": "0|[1-9][0-9]{0,18}",
    "safesend-reason": "UNREADABLE_EVENT|UNKNOWN_TRANSFER|DETAILS_DO_NOT_MATCH|EVENT_ID_REUSED",
    "safesend-set-aside-at": r"[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,9})?Z",
}
BROKER = os.environ["KAFKA_BOOTSTRAP_SERVERS"]
SECONDS = 30
# More than the original topics take, so that Kafka decides what is too large, and not the library with its estimate.
MAX_BYTES = 2097152
# Set by dead-letters.sh after a yes to --all: send only what is before this offset, because only that was shown.
CONFIRMED_BEFORE = os.environ.get("CONFIRMED_BEFORE")
# dead-letters.sh expects this at the very end. Without it, output is missing.
last_line = "== complete"
USAGE = """Usage: dead-letters.sh list [wallet|cases|fraud]
       dead-letters.sh replay <wallet|cases|fraud> <topic>/<partition>/<offset>
       dead-letters.sh replay <wallet|cases|fraud> --all"""


@dataclass
class Letter:
    offset: int  # In the topic of the service that set it aside.
    details: dict[str, str] | None  # None if the headers are not exactly as agreed.
    content: bytes  # A hash of the topic, the key and the value, to recognise the same event.

    @property
    def topic(self) -> str:
        return self.details["safesend-original-topic"]

    @property
    def position(self) -> str:
        return "/".join(self.details[f"safesend-original-{name}"] for name in ("topic", "partition", "offset"))


def read_details(service: str, headers: tuple) -> dict[str, str] | None:
    details = {name: (value or b"").decode("ascii", "replace") for name, value in headers}
    if len(headers) != len(HEADERS) or details.keys() != HEADERS.keys():
        return None
    if not all(re.fullmatch(pattern, details[name]) for name, pattern in HEADERS.items()):
        return None
    return details if details["safesend-original-topic"] in SERVICES[service] else None


def read_letter(service: str, record: ConsumerRecord) -> Letter:
    details = read_details(service, record.headers)
    content = repr((details and details["safesend-original-topic"], record.key, record.value))
    return Letter(record.offset, details, hashlib.sha256(content.encode()).digest())


def open_consumer() -> AIOKafkaConsumer:
    # No consumer group, so reading leaves no trace.
    return AIOKafkaConsumer(bootstrap_servers=BROKER, enable_auto_commit=False, auto_offset_reset="earliest")


async def read(consumer: AIOKafkaConsumer, service: str) -> list[Letter]:
    """Everything that is there at this moment, without keys and values: they can be large, and memory is small."""
    partition = dead_letters_of(service)
    async with asyncio.timeout(SECONDS):
        if partition.topic not in await consumer.topics():
            sys.exit(f"The topic {partition.topic} does not exist yet. Start Kafka again to create it.")
        position = (await consumer.beginning_offsets([partition]))[partition]
        end = (await consumer.end_offsets([partition]))[partition]
    if CONFIRMED_BEFORE:
        end = min(end, int(CONFIRMED_BEFORE))
    # Together and without waiting in between. Otherwise the library may first go to the end by itself, and the list
    # would look empty.
    consumer.assign([partition])
    consumer.seek(partition, position)
    letters = []
    last_progress = time.monotonic()
    while position < end:
        async with asyncio.timeout(SECONDS):
            try:
                # One at a time, so that the position is known if the library cannot read a record.
                records = await consumer.getmany(partition, timeout_ms=1000, max_records=1)
            except UnicodeDecodeError:
                # The name of a header is not text. Without this step, one such record would hide all the others.
                letters.append(Letter(position, None, b""))
                consumer.seek(partition, position + 1)
                records = {}
            before, position = position, await consumer.position(partition)
        letters += [read_letter(service, record) for record in records.get(partition, []) if record.offset < end]
        # getmany() also returns nothing, and no error, while Kafka is gone.
        if position != before:
            last_progress = time.monotonic()
        elif time.monotonic() - last_progress > SECONDS:
            raise TimeoutError
    return letters


def dead_letters_of(service: str) -> TopicPartition:
    return TopicPartition(f"{service}.dead-letter", 0)


def disputed(letters: list[Letter]) -> set[str]:
    """Positions with more than one content. Kafka stores one event at each, so all but one of them must be false."""
    contents = {}
    for letter in letters:
        if letter.details:
            contents.setdefault(letter.position, set()).add(letter.content)
    return {position for position, found in contents.items() if len(found) > 1}


def different(letters: list[Letter]) -> list[Letter]:
    """The first of each event, in order. One can be there twice: as a second copy, or set aside again after a replay."""
    first = {}
    for letter in letters:
        first.setdefault(letter.content, letter)
    return list(first.values())


def counts(names) -> str:
    return ", ".join(f"{name} {count}" for name, count in sorted(Counter(names).items()))


async def show(service: str) -> None:
    async with open_consumer() as consumer:
        letters = await read(consumer, service)
    usable = [letter for letter in letters if letter.details]
    refused = disputed(letters)
    print(f"== {service}: {len(letters)} set aside, {len(different(usable))} different")
    seen = set()
    for letter in letters:
        if not letter.details:
            print(f"{service}.dead-letter/0/{letter.offset}  UNUSABLE HEADERS, cannot be replayed")
            continue
        note = "  (same event as one above)" if letter.content in seen else ""
        if letter.position in refused:
            note = "  DIFFERENT CONTENT AT THIS POSITION, cannot be replayed"
        seen.add(letter.content)
        print(f"{letter.position}  {letter.details['safesend-reason']}  {letter.details['safesend-set-aside-at']}{note}")
    if usable:
        print(f"Reasons: {counts(letter.details['safesend-reason'] for letter in usable)}")


async def send(consumer: AIOKafkaConsumer, producer: AIOKafkaProducer, service: str, letter: Letter) -> str:
    partition = dead_letters_of(service)
    async with asyncio.timeout(SECONDS):
        consumer.seek(partition, letter.offset)
        record = await consumer.getone(partition)
        if read_letter(service, record) != letter:
            raise LookupError  # Kafka has deleted it since it was listed.
        if record.key is None and record.value is None:
            # The library's send() refuses this, but a batch takes it. Without a key any partition is right.
            batch = producer.create_batch()
            batch.append(key=None, value=None, timestamp=None)
            sent = await (await producer.send_batch(batch, letter.topic, partition=0))
        else:
            # Chooses the partition from the key in the same way as the Java services.
            sent = await producer.send_and_wait(letter.topic, record.value, record.key)
    return f"{sent.topic}/{sent.partition}/{sent.offset}"


async def replay(service: str, wanted: str) -> int:
    global last_line
    async with open_consumer() as consumer:
        letters = await read(consumer, service)
        refused = disputed(letters)
        if wanted in refused:
            print(f"Refused: there are events with different content at {wanted}, so at least one is false.")
            return 1
        usable = [letter for letter in letters if letter.details and letter.position not in refused]
        chosen = different([letter for letter in usable if wanted in ("--all", letter.position)])
        unusable = len(letters) - len(usable) if wanted == "--all" else 0
        if unusable and not CONFIRMED_BEFORE:
            print(f"Cannot be replayed: {unusable}. 'list' shows them and why.")
        if not chosen:
            where = "" if wanted == "--all" else f" at {wanted}"
            print(f"Nothing to send: {service} has set aside no usable event{where}.")
            return 1 if unusable or where else 0
        if wanted == "--all" and not CONFIRMED_BEFORE:
            print(f"Will send back {len(chosen)}: {counts(letter.topic for letter in chosen)}.")
            print(f"Repeats left out: {len(usable) - len(chosen)}. Every service that reads these topics gets the events.")
            last_line = f"== ask {letters[-1].offset + 1}"
            return 0

        sent = unconfirmed = 0
        # One at a time and in order, so that the events of one sender stay in order.
        async with AIOKafkaProducer(bootstrap_servers=BROKER, acks="all", max_request_size=MAX_BYTES) as producer:
            for letter in chosen:
                if sent % 20 == 0:
                    # The library keeps events it has handled until Python looks for such leftovers. Python goes by
                    # their number and not their size, so about 100 large ones would fill the memory first.
                    gc.collect()
                try:
                    new_position = await send(consumer, producer, service, letter)
                    sent += 1
                    print(f"sent {letter.position} again, as {new_position}", flush=True)
                except (KafkaError, TimeoutError, LookupError) as error:
                    unconfirmed += 1
                    # Only the kind of error, because its text could repeat content. After a time limit the library
                    # may still send the event, also while it closes.
                    print(f"FAIL {letter.position}: {type(error).__name__}. Not confirmed. It may have been sent; "
                          "sending it again is safe.", flush=True)
                    if isinstance(error, TimeoutError):
                        print("Stopped, because Kafka does not answer.", flush=True)
                        break
    untried = len(chosen) - sent - unconfirmed
    print(f"{sent} sent, {unconfirmed} not confirmed{f', {untried} not tried' if untried else ''}.")
    return 1 if unconfirmed or unusable else 0


async def main(arguments: list[str]) -> int:
    position = "/".join(f"({HEADERS[f'safesend-original-{name}']})" for name in ("topic", "partition", "offset"))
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


# While Kafka is gone the library logs several lines a second, which would hide the one message that matters.
logging.disable()
try:
    sys.exit(asyncio.run(main(sys.argv[1:])))
except asyncio.CancelledError:
    # The library raises this when it is closed while it waits to connect again.
    sys.exit("Stopped, because Kafka did not answer. Is it running and healthy?")
except (KafkaError, TimeoutError) as problem:
    sys.exit(f"Stopped, because Kafka did not answer as expected: {type(problem).__name__}. Is it running and healthy?")
finally:
    print(last_line, flush=True)
