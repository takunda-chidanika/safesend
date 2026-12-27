from app.domain.transfer import ScoreRequest, Transfer
from app.domain.verdict import Verdict
from app.messaging.confirmed_producer import ConfirmedProducer
from app.messaging.scored_event import write_scored_event


class ScoredEventPublisher:
    def __init__(self, kafka: ConfirmedProducer, topic: str) -> None:
        self._kafka = kafka
        self._topic = topic

    def write(self, request: ScoreRequest, verdict: Verdict) -> str:
        return write_scored_event(request, verdict)

    async def publish(self, transfer: Transfer, event: str) -> None:
        # The key keeps one sender's transfers in order.
        key = str(transfer.sender_account_id).encode()
        async with self._kafka.connected() as producer:
            await producer.send_and_wait(self._topic, event.encode(), key)
