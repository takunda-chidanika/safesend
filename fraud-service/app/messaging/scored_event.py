"""Writes the events of contracts/transfer.scored.v1.schema.json."""
import json
from datetime import UTC, datetime
from uuid import uuid4

from app.domain.money import CURRENCY
from app.domain.transfer import ScoreRequest
from app.domain.verdict import Verdict


def write_scored_event(request: ScoreRequest, verdict: Verdict) -> str:
    transfer = request.transfer
    final = verdict.final
    return json.dumps({
        "eventId": str(uuid4()),
        "type": "transfer.scored",
        "version": 1,
        "occurredAt": datetime.now(UTC).isoformat(timespec="milliseconds").replace("+00:00", "Z"),
        "correlationId": str(request.correlation_id),
        "data": {
            "transferId": str(transfer.id),
            "senderAccountId": str(transfer.sender_account_id),
            "recipientAccountId": str(transfer.recipient_account_id),
            "amount": str(transfer.amount),
            "currency": CURRENCY,
            # The old rule has no score. 0 would claim that it scored the payment as safe.
            "score": final.score,
            "decision": final.decision,
            "decidedBy": verdict.decided_by,
            "reasons": final.reasons,
        },
    })
