# Fraud service

Decides whether a payment is approved or goes to a person. It reads `transfer.requested` from Kafka and answers with `transfer.scored`. Both events are described in `contracts/`.

> **Kafka has no login yet.** Any container on the `data` network could publish a request: PostgreSQL, Keycloak, the wallet and this service. That is why this service publishes no port and why its input is checked strictly.

## The rule

| Amount | Decision | Reason |
|---|---|---|
| Under 5000.00 | `APPROVE` | none |
| 5000.00 or more | `REVIEW` | `AMOUNT_AT_OR_OVER_LIMIT` |

This is the old rule. `FRAUD_MODE` must be `LEGACY`. With any other value the service refuses to start, because the new rules do not exist yet.

## What happens to each event

1. Check it against the contract.
2. Save the decision, the history row and the audit entry in one transaction.
3. Publish the event and wait for Kafka to confirm.
4. Commit the offset.

- A repeated event publishes the saved decision, always with the same `eventId`. It is never decided twice.
- An event that cannot be processed is tried again without end, and holds back the later events in its partition. Look for `will be tried again` in the log, with the topic, partition and offset. Kafka deletes events after 7 days, so act before that.
- If Kafka or the database is down, the service keeps trying to connect.

The reasons are in `documentation/adr/0005-save-publish-commit.md`.

## Health

`GET /health` on port 8000 answers `200` while the consumer is reading, otherwise `503`. During a database outage it stays `200`: the consumer runs, and each event waits for its next try.

## Audit log

Each decision adds one row to `audit_log`: `APPROVE` or `REVIEW`, with IDs and codes only. `REPUBLISHED` is added when the saved decision was published on a later attempt. The first attempt may not have reached Kafka.

- A decision and its row are saved together, so neither exists without the other.
- The `REPUBLISHED` row is written after publishing. If it cannot be written, the event is tried again.
- An event that is still being retried is only in the technical log, because nothing has been done yet.
- Triggers refuse changes. They stop mistakes, not an attacker with the service's password: `fraud_user` owns the table, so it could remove the triggers.

## Settings

All are required, except `DB_PORT`, which is 5432 without a value.

`FRAUD_MODE`, `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`

## Folders

The same as in the Java services. Start reading at `app/service/impl/score_transfer_service_impl.py`.

| Folder | Holds |
|---|---|
| `controller/` | `/health` |
| `service/` | Interfaces, written as `typing.Protocol`, with the implementation in `impl/` |
| `domain/`, `enums/` | The old rule, money and transfers, in plain Python |
| `repository/` | PostgreSQL, and the SQL files in `migrations/` |
| `messaging/` | The Kafka consumer and publisher |
| `config/` | Settings and logging. `main.py` wires everything together |

## Build and test

Needs Python 3.13 and Docker. The tests start their own Kafka and PostgreSQL.

```bash
python3.13 -m venv .venv
.venv/bin/pip install -r requirements-dev.txt
.venv/bin/python -m pytest
```

To change a library, edit `requirements.in` or `requirements-dev.in`, then:

```bash
uv pip compile --universal --python-version 3.13 --generate-hashes requirements.in -o requirements.txt
uv pip compile --universal --python-version 3.13 --generate-hashes requirements-dev.in -o requirements-dev.txt
```

Never edit an applied migration. Add a new file with the next number.
