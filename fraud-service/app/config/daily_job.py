import asyncio
import logging
from collections.abc import Awaitable, Callable

# Not at once, because the first start still has to create the tables.
START_SECONDS = 60
RETRY_SECONDS = 60 * 60
# A little less than a day, so that the time of the job itself and one failure still fit into the day.
NEXT_SECONDS = 23 * 60 * 60

log = logging.getLogger(__name__)


async def run_daily(name: str, job: Callable[[], Awaitable[None]]) -> None:
    """Runs the job soon after the start and then about once a day, until it is cancelled. A failure never ends it."""
    await asyncio.sleep(START_SECONDS)
    while True:
        try:
            await job()
            wait = NEXT_SECONDS
        except Exception as error:
            # The kind only, because the text of a library's error can repeat data.
            log.error("%s failed: %s. It is tried again in an hour", name, type(error).__name__)
            wait = RETRY_SECONDS
        await asyncio.sleep(wait)
