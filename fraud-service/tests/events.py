"""Builds events for the tests, starting from the examples in contracts/."""
import copy
import json
from pathlib import Path
from typing import Any
from uuid import uuid4

from jsonschema import Draft202012Validator

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"
MISSING = object()


def requested(**changes: Any) -> dict[str, Any]:
    """A valid transfer.requested with new IDs. Field names are unique, so changes need no path."""
    event = json.loads((CONTRACTS / "examples" / "transfer.requested.v1.json").read_text())
    event |= {"eventId": str(uuid4()), "correlationId": str(uuid4())}
    event["data"] |= {name: str(uuid4()) for name in ("transferId", "senderAccountId", "recipientAccountId")}
    for name, value in changes.items():
        target = event if name in event else event["data"]
        if value is MISSING:
            del target[name]
        else:
            target[name] = value
    return event


def encode(event: object) -> bytes:
    return json.dumps(event).encode()


def assert_matches_contract(event: dict[str, Any]) -> None:
    """Strict, as contracts/README.md asks of producers: a field the schema does not name is an error."""
    schema = copy.deepcopy(json.loads((CONTRACTS / "transfer.scored.v1.schema.json").read_text()))
    schema["additionalProperties"] = False
    schema["properties"]["data"]["additionalProperties"] = False
    Draft202012Validator(schema).validate(event)
