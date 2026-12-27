import asyncio
import socket
import time
from collections.abc import AsyncIterator, Awaitable, Callable, Iterator
from dataclasses import dataclass
from uuid import uuid4

import asyncpg
import pytest
from aiokafka import AIOKafkaConsumer, AIOKafkaProducer, TopicPartition
from aiokafka.admin import AIOKafkaAdminClient, NewTopic
from testcontainers.core.container import DockerContainer

from app.config.settings import Settings
from app.enums.mode import Mode
from app.repository.migration_runner import migrate
from tests.door import Door
from tests.world import PARTITIONS, World

PASSWORD = "dummy-test-password"
# Nothing listens there. A test that needs keys starts its own server.
LOGIN = {"jwt_issuer": "http://localhost:8080/auth/realms/safesend", "jwt_keys_url": "http://127.0.0.1:1/certs"}


@dataclass(frozen=True)
class KafkaPorts:
    direct: int
    # Clients that connect through the door are told by Kafka to keep using it.
    door: int
    behind_door: int


def free_port() -> int:
    with socket.socket() as chosen:
        chosen.bind(("127.0.0.1", 0))
        return chosen.getsockname()[1]


async def _until_it_answers(connect: Callable[[], Awaitable[None]]) -> None:
    deadline = time.monotonic() + 90
    while True:
        try:
            return await connect()
        except Exception:
            assert time.monotonic() < deadline, "The container did not start"
            await asyncio.sleep(0.2)


@pytest.fixture(scope="session")
def postgres_port() -> Iterator[int]:
    # The same image as in docker-compose.yml.
    container = DockerContainer("postgres:18.7-alpine3.25").with_env("POSTGRES_PASSWORD", PASSWORD)
    with container.with_exposed_ports(5432) as postgres:
        port = int(postgres.get_exposed_port(5432))

        async def connect() -> None:
            await (await _database(port, "postgres")).close()

        asyncio.run(_until_it_answers(connect))
        yield port


@pytest.fixture(scope="session")
def kafka_ports() -> Iterator[KafkaPorts]:
    ports = KafkaPorts(free_port(), free_port(), free_port())
    container = DockerContainer("apache/kafka:4.4.0")
    container.with_bind_ports(29092, ports.direct).with_bind_ports(29093, ports.behind_door)
    for name, value in {
        "KAFKA_NODE_ID": "1",
        "KAFKA_PROCESS_ROLES": "broker,controller",
        "KAFKA_LISTENERS": "DIRECT://:29092,DOOR://:29093,CONTROLLER://:9093",
        "KAFKA_ADVERTISED_LISTENERS": f"DIRECT://127.0.0.1:{ports.direct},DOOR://127.0.0.1:{ports.door}",
        "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP": "DIRECT:PLAINTEXT,DOOR:PLAINTEXT,CONTROLLER:PLAINTEXT",
        "KAFKA_INTER_BROKER_LISTENER_NAME": "DIRECT",
        "KAFKA_CONTROLLER_LISTENER_NAMES": "CONTROLLER",
        "KAFKA_CONTROLLER_QUORUM_VOTERS": "1@localhost:9093",
        "KAFKA_AUTO_CREATE_TOPICS_ENABLE": "false",
        "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR": "1",
        "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR": "1",
        "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR": "1",
        # Kafka normally waits 3 seconds for more members before a group starts.
        "KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS": "0",
        "KAFKA_HEAP_OPTS": "-Xms512m -Xmx512m",
    }.items():
        container.with_env(name, value)
    with container:

        async def connect() -> None:
            admin = AIOKafkaAdminClient(bootstrap_servers=f"127.0.0.1:{ports.direct}")
            try:
                await admin.start()
            finally:
                await admin.close()

        asyncio.run(_until_it_answers(connect))
        yield ports


@pytest.fixture
async def database(postgres_port: int) -> AsyncIterator[asyncpg.Pool]:
    """An empty database of its own for each test."""
    name = f"fraud_{uuid4().hex}"
    server = await _database(postgres_port, "postgres")
    await server.execute(f"CREATE DATABASE {name}")
    await server.close()
    async with asyncpg.create_pool(host="127.0.0.1", port=postgres_port, user="postgres", password=PASSWORD,
                                   database=name, min_size=0) as pool:
        yield pool


@pytest.fixture
async def saved(database: asyncpg.Pool) -> asyncpg.Pool:
    """A database with the tables of the service."""
    await migrate(database)
    return database


@pytest.fixture
async def settings(postgres_port: int, saved: asyncpg.Pool) -> Settings:
    """Kafka does not answer here. The comparison must not need it."""
    return Settings(
        fraud_mode=Mode.SHADOW, db_host="127.0.0.1", db_port=postgres_port,
        db_name=await saved.fetchval("SELECT current_database()"), db_user="postgres", db_password=PASSWORD,
        kafka_bootstrap_servers="127.0.0.1:1", **LOGIN)


@pytest.fixture
async def world(postgres_port: int, kafka_ports: KafkaPorts, database: asyncpg.Pool) -> AsyncIterator[World]:
    """Topics, a consumer group and a database that no other test uses."""
    unique = uuid4().hex
    kafka = f"127.0.0.1:{kafka_ports.direct}"
    settings = Settings(
        fraud_mode=Mode.LEGACY,
        db_host="127.0.0.1", db_port=postgres_port, db_name=await database.fetchval("SELECT current_database()"),
        db_user="postgres", db_password=PASSWORD, kafka_bootstrap_servers=kafka, **LOGIN,
        requested_topic=f"requested-{unique}", scored_topic=f"scored-{unique}",
        dead_letter_topic=f"dead-letter-{unique}", consumer_group=f"group-{unique}",
    )
    admin = AIOKafkaAdminClient(bootstrap_servers=kafka)
    await admin.start()
    async with (
        AIOKafkaProducer(bootstrap_servers=kafka, acks="all") as producer,
        AIOKafkaConsumer(bootstrap_servers=kafka, auto_offset_reset="earliest") as output,
    ):
        topics = [settings.requested_topic, settings.scored_topic]
        await admin.create_topics([
            *(NewTopic(topic, PARTITIONS, 1) for topic in topics),
            # The same size as in infra/kafka/create-topics.sh.
            NewTopic(settings.dead_letter_topic, 1, 1, topic_configs={"max.message.bytes": "2097152"})])
        output.assign([*(TopicPartition(settings.scored_topic, number) for number in range(PARTITIONS)),
                       TopicPartition(settings.dead_letter_topic, 0)])
        yield World(settings, database, producer, output, admin)
    await admin.close()


@pytest.fixture
async def kafka_door(kafka_ports: KafkaPorts) -> AsyncIterator[Door]:
    door = Door(kafka_ports.door, kafka_ports.behind_door)
    yield door
    await door.close()


@pytest.fixture
async def postgres_door(postgres_port: int) -> AsyncIterator[Door]:
    door = Door(free_port(), postgres_port)
    yield door
    await door.close()


def _database(port: int, name: str):
    return asyncpg.connect(host="127.0.0.1", port=port, user="postgres", password=PASSWORD, database=name, timeout=5)
