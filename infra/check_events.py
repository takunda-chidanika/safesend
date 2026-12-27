"""Checks the event schemas against good and deliberately bad events. Run by check_platform.sh."""
import copy
import json
import sys
from pathlib import Path

from jsonschema import Draft202012Validator

CONTRACTS = Path(sys.argv[1])
REQUESTED, SCORED, RESOLVED = "transfer.requested.v1", "transfer.scored.v1", "case.resolved.v1"
MISSING = object()
OLD_APPROVE = {"data.decidedBy": "OLD", "data.score": None, "data.decision": "APPROVE", "data.reasons": []}
OLD_REVIEW = {**OLD_APPROVE, "data.decision": "REVIEW", "data.reasons": ["AMOUNT_AT_OR_OVER_LIMIT"]}

# (what it shows, event, changes to the example, should it be accepted)
CASES = [
    ("unknown optional field", REQUESTED, {"data.channel": "WEB"}, True),
    ("smallest amount", REQUESTED, {"data.amount": "0.01"}, True),
    ("OLD approval", SCORED, OLD_APPROVE, True),
    ("OLD review", SCORED, OLD_REVIEW, True),
    ("NEW approval with score 0", SCORED, {"data.score": 0, "data.decision": "APPROVE", "data.reasons": []}, True),
    *(("other currency", event, {"data.currency": "ZAR"}, False) for event in (REQUESTED, SCORED, RESOLVED)),
    ("numeric amount", REQUESTED, {"data.amount": 3000.00}, False),
    ("zero amount", REQUESTED, {"data.amount": "0.00"}, False),
    ("negative amount", REQUESTED, {"data.amount": "-1.00"}, False),
    ("amount with one decimal", REQUESTED, {"data.amount": "3000.0"}, False),
    ("amount ending in a newline", REQUESTED, {"data.amount": "3000.00\n"}, False),
    ("missing eventId", REQUESTED, {"eventId": MISSING}, False),
    ("eventId that is not a UUID", REQUESTED, {"eventId": "123"}, False),
    ("time without a zone", REQUESTED, {"occurredAt": "2026-12-27T08:00:00"}, False),
    ("wrong version", REQUESTED, {"version": 2}, False),
    ("numeric amount", SCORED, {"data.amount": 3000.00}, False),
    ("zero amount", SCORED, {"data.amount": "0.00"}, False),
    ("missing eventId", SCORED, {"eventId": MISSING}, False),
    ("NEW with a null score", SCORED, {"data.score": None}, False),
    ("NEW with a negative score", SCORED, {"data.score": -1}, False),
    ("OLD with a number", SCORED, {**OLD_REVIEW, "data.score": 50}, False),
    ("OLD that blocks", SCORED, {**OLD_REVIEW, "data.decision": "BLOCK"}, False),
    ("OLD approval with a reason", SCORED, {**OLD_APPROVE, "data.reasons": ["NEW_RECIPIENT"]}, False),
    ("OLD review with a NEW reason", SCORED, {**OLD_REVIEW, "data.reasons": ["NEW_RECIPIENT"]}, False),
    ("OLD review with an extra reason", SCORED, {**OLD_REVIEW, "data.reasons": ["AMOUNT_AT_OR_OVER_LIMIT", "NEW_RECIPIENT"]}, False),
    ("OLD review without a reason", SCORED, {**OLD_REVIEW, "data.reasons": []}, False),
    ("REVIEW without a reason", SCORED, {"data.reasons": []}, False),
    ("reason ending in a newline", SCORED, {"data.reasons": ["NEW_RECIPIENT\n"]}, False),
    ("unknown optional field", RESOLVED, {"data.channel": "WEB"}, True),
    ("rejection", RESOLVED, {"data.decision": "REJECT"}, True),
    ("numeric amount", RESOLVED, {"data.amount": 3000.00}, False),
    ("zero amount", RESOLVED, {"data.amount": "0.00"}, False),
    ("missing eventId", RESOLVED, {"eventId": MISSING}, False),
    ("missing correlationId", RESOLVED, {"correlationId": MISSING}, False),
    ("type of another event", RESOLVED, {"type": "transfer.scored"}, False),
    ("wrong version", RESOLVED, {"version": 2}, False),
    ("decision that only fraud makes", RESOLVED, {"data.decision": "BLOCK"}, False),
    ("decision that decides nothing", RESOLVED, {"data.decision": "REVIEW"}, False),
    ("analyst's name instead of the ID", RESOLVED, {"data.resolvedBy": "Invented Person"}, False),
    ("analyst that is null", RESOLVED, {"data.resolvedBy": None}, False),
    *((f"missing {field}", RESOLVED, {f"data.{field}": MISSING}, False) for field in (
        "caseId", "transferId", "senderAccountId", "recipientAccountId", "amount", "currency", "decision", "resolvedBy")),
]


def changed(example: dict, changes: dict) -> dict:
    event = copy.deepcopy(example)
    for path, value in changes.items():
        *parents, field = path.split(".")
        target = event
        for parent in parents:
            target = target[parent]
        if value is MISSING:
            del target[field]
        else:
            target[field] = value
    return event


def strict(schema: dict) -> dict:
    """The version for producer tests: a field the schema does not name is an error."""
    closed = copy.deepcopy(schema)
    closed["additionalProperties"] = False
    closed["properties"]["data"]["additionalProperties"] = False
    return closed


failures = 0


def report(name: str, passed: bool) -> None:
    global failures
    failures += not passed
    print(f"{'ok  ' if passed else 'FAIL'} {name}")


schemas, examples = {}, {}
for event in (REQUESTED, SCORED, RESOLVED):
    schemas[event] = json.loads((CONTRACTS / f"{event}.schema.json").read_text())
    examples[event] = json.loads((CONTRACTS / "examples" / f"{event}.json").read_text())
    Draft202012Validator.check_schema(schemas[event])
    report(f"{event}: example matches, with no extra fields", Draft202012Validator(strict(schemas[event])).is_valid(examples[event]))

for name, event, changes, accepted in CASES:
    valid = Draft202012Validator(schemas[event]).is_valid(changed(examples[event], changes))
    report(f"{event}: {'accepts' if accepted else 'rejects'} {name}", valid == accepted)

leak = changed(examples[REQUESTED], {"data.senderName": "Invented Person"})
report("strict producer check rejects an unknown field", not Draft202012Validator(strict(schemas[REQUESTED])).is_valid(leak))
for field, value in (("note", "Called the customer"), ("hasNote", True), ("score", 50), ("reasons", ["NEW_RECIPIENT"])):
    leak = changed(examples[RESOLVED], {f"data.{field}": value})
    report(f"strict producer check rejects {field} in {RESOLVED}", not Draft202012Validator(strict(schemas[RESOLVED])).is_valid(leak))

sys.exit(1 if failures else 0)
