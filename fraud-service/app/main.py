"""Wires the layers together. Start it with: python -m app.main"""
import asyncio
import os
import sys
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from functools import partial
from typing import TYPE_CHECKING

import asyncpg
import uvicorn
from fastapi import FastAPI

from app.client.keycloak_keys import KeycloakKeys
from app.client.keycloak_token_checker import KeycloakTokenChecker
from app.config.daily_job import run_daily
from app.config.logs import configure_logging
from app.config.settings import Settings, SettingsError
from app.controller import comparison as comparison_controller
from app.controller import health
from app.controller import summaries as summaries_controller
from app.exception.problem_handlers import add_problem_details
from app.messaging.confirmed_producer import ConfirmedProducer
from app.messaging.kafka_dead_letter_publisher import MAX_COPY_BYTES, KafkaDeadLetterPublisher
from app.messaging.scored_event_publisher import ScoredEventPublisher
from app.messaging.transfer_consumer import TransferConsumer
from app.repository.migration_runner import migrate
from app.repository.postgres_comparison_reader import PostgresComparisonReader
from app.repository.postgres_decision_store import PostgresDecisionStore
from app.repository.postgres_refused_access_log import PostgresRefusedAccessLog
from app.repository.postgres_refused_event_log import PostgresRefusedEventLog
from app.repository.postgres_summary_store import PostgresSummaryStore
from app.service.case_summary_service import CaseSummaryService
from app.service.comparison_access_service import ComparisonAccessService
from app.service.comparison_service import ComparisonService
from app.service.impl.ai_case_summary_service_impl import AiCaseSummaryServiceImpl
from app.service.impl.case_summary_service_impl import CaseSummaryServiceImpl
from app.service.impl.comparison_access_service_impl import ComparisonAccessServiceImpl
from app.service.impl.comparison_service_impl import ComparisonServiceImpl
from app.service.impl.plain_summary_writer import PlainSummaryWriter
from app.service.impl.score_transfer_service_impl import ScoreTransferServiceImpl
from app.service.impl.set_aside_event_service_impl import SetAsideEventServiceImpl
from app.service.impl.summary_access_service_impl import SummaryAccessServiceImpl
from app.service.summary_access_service import SummaryAccessService

if TYPE_CHECKING:
    from app.client.openai_model import OpenAiModel

PORT = 8000
# Docker kills the container after 10 seconds. These two and closing two Kafka clients (2 seconds each) stay below that.
REQUEST_STOP_SECONDS = 1
STOP_SECONDS = 4
COMPARISON_QUERY_SECONDS = 2
SUMMARY_QUERY_SECONDS = 2


@asynccontextmanager
async def running(settings: Settings) -> AsyncIterator[TransferConsumer]:
    """The consumer runs while the "async with" block does."""
    # min_size=0 connects only when needed, so a database that is down does not stop the start.
    database = await asyncpg.create_pool(
        host=settings.db_host, port=settings.db_port, database=settings.db_name, user=settings.db_user,
        password=settings.db_password, min_size=0, max_size=2, timeout=5, command_timeout=10,
    )
    producer = ConfirmedProducer(settings.kafka_bootstrap_servers)
    # Only copies may be larger than a normal event, so they have a producer of their own.
    copy_producer = ConfirmedProducer(settings.kafka_bootstrap_servers, MAX_COPY_BYTES)
    scoring = ScoreTransferServiceImpl(
        PostgresDecisionStore(database), ScoredEventPublisher(producer, settings.scored_topic), settings.fraud_mode)
    setting_aside = SetAsideEventServiceImpl(
        PostgresRefusedEventLog(database), KafkaDeadLetterPublisher(copy_producer, settings.dead_letter_topic))
    consumer = TransferConsumer(settings.kafka_bootstrap_servers, settings.requested_topic, settings.consumer_group,
                                scoring, setting_aside, prepare=partial(migrate, database))
    task = asyncio.create_task(consumer.run())
    try:
        yield consumer
    finally:
        consumer.stop()
        await asyncio.wait({task}, timeout=STOP_SECONDS)
        task.cancel()
        await asyncio.gather(task, return_exceptions=True)
        # Together, so that a second producer does not make stopping slower.
        await asyncio.gather(producer.stop(), copy_producer.stop())
        database.terminate()


@asynccontextmanager
async def comparing(settings: Settings) -> AsyncIterator[tuple[ComparisonAccessService, ComparisonService]]:
    """Comparisons have their own two connections, so a slow one never holds a connection that scoring needs."""
    keys = KeycloakKeys(settings.jwt_keys_url)
    database = await asyncpg.create_pool(
        host=settings.db_host, port=settings.db_port, database=settings.db_name, user=settings.db_user,
        password=settings.db_password, min_size=0, max_size=2, timeout=2,
        command_timeout=COMPARISON_QUERY_SECONDS,
    )
    try:
        yield (
            ComparisonAccessServiceImpl(
                KeycloakTokenChecker(keys, settings.jwt_issuer), PostgresRefusedAccessLog(database)),
            ComparisonServiceImpl(PostgresComparisonReader(database), settings.fraud_mode))
    finally:
        # Neither waits, so stopping takes no longer than before.
        keys.close()
        database.terminate()


@asynccontextmanager
async def summarizing(
    settings: Settings, model: "OpenAiModel | None" = None
) -> AsyncIterator[tuple[SummaryAccessService, CaseSummaryService]]:
    """Summaries have connections and keys of their own too, so neither scoring nor an analyst can hold them up."""
    keys = KeycloakKeys(settings.jwt_keys_url)
    database = await asyncpg.create_pool(
        host=settings.db_host, port=settings.db_port, database=settings.db_name, user=settings.db_user,
        password=settings.db_password, min_size=0, max_size=2, timeout=2, command_timeout=SUMMARY_QUERY_SECONDS,
    )
    store = PostgresSummaryStore(database)
    summaries: CaseSummaryService = CaseSummaryServiceImpl(store, PlainSummaryWriter())
    if model is not None:
        summaries = AiCaseSummaryServiceImpl(store, store, model, summaries)
    cleaning = asyncio.create_task(run_daily("Deleting old summaries", summaries.delete_expired))
    try:
        yield (
            SummaryAccessServiceImpl(
                KeycloakTokenChecker(keys, settings.jwt_issuer), PostgresRefusedAccessLog(database)),
            summaries)
    finally:
        keys.close()
        # Closed first, so that the job cannot wait for a database that hangs.
        database.terminate()
        cleaning.cancel()
        await asyncio.wait({cleaning}, timeout=0.5)
        if model is not None:
            await model.close()


def load_ai(settings: Settings) -> "OpenAiModel | None":
    """None if there is no key. Then the library is not even loaded, and nothing can be sent."""
    if settings.openai_api_key is None:
        return None
    from app.client.openai_model import OpenAiModel
    return OpenAiModel(settings.openai_api_key)


def create_app(settings: Settings) -> FastAPI:
    # Before the service starts to work, because loading the library takes a moment and would hold up payments.
    model = load_ai(settings)

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        async with (
            running(settings) as consumer,
            comparing(settings) as (access, comparison),
            summarizing(settings, model) as (summary_access, summaries),
        ):
            app.state.is_healthy = consumer.is_healthy
            app.state.access = access
            app.state.comparison = comparison
            app.state.summary_access = summary_access
            app.state.summaries = summaries
            yield

    # The pages /docs and /redoc load scripts from the internet. The description itself, /openapi.json, stays open as in
    # the other services. redirect_slashes would answer another spelling of an address with a redirect.
    app = FastAPI(
        title="fraud-service", lifespan=lifespan, docs_url=None, redoc_url=None, redirect_slashes=False)
    app.include_router(health.router)
    app.include_router(comparison_controller.router)
    app.include_router(summaries_controller.router)
    add_problem_details(app)
    return app


def main() -> None:
    configure_logging()
    try:
        settings = Settings.from_environment(os.environ)
    except SettingsError as error:
        sys.exit(f"The fraud service does not start: {error}")
    # In the container every interface is needed. Compose publishes no port.
    uvicorn.run(create_app(settings), host="0.0.0.0", port=PORT, access_log=False, log_config=None,
                timeout_graceful_shutdown=REQUEST_STOP_SECONDS)


if __name__ == "__main__":
    main()
