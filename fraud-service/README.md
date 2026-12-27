# Fraud service

Decides whether a payment is approved, goes to a person or is blocked. It reads `transfer.requested` from Kafka and answers with `transfer.scored`. Both events are described in `contracts/`.

> **Kafka has no login yet.** Any container on the `data` network could publish a request: PostgreSQL, Keycloak, the wallet and this service. That is why this service publishes no port and why its input is checked strictly.

## Who decides

| `FRAUD_MODE` | Who decides | What is saved |
|---|---|---|
| `LEGACY` | Old rule | Old result |
| `SHADOW` | Old rule | Both results |
| `LIVE` | New rules and the safeguard | Both results |

- To switch, change the setting and restart. With a missing or unknown mode the service refuses to start.
- In `SHADOW` the new rules never change the outcome. If they fail or need more than 3 seconds, the old decision is saved without them, and the row in `decisions` says `new_failed`.
- A payment that already has a decision keeps it, whatever the mode is now.

The reasons are in `documentation/adr/0008-three-fraud-modes.md`.

## The old rule

| Amount | Decision | Reason |
|---|---|---|
| Under 5000.00 | `APPROVE` | none |
| 5000.00 or more | `REVIEW` | `AMOUNT_AT_OR_OVER_LIMIT` |

## The new rules

| Code | Fires when | Points |
|---|---|---|
| `NEW_RECIPIENT` | No earlier approved payment to this account | 15 |
| `HIGH_VELOCITY` | Sixth or later payment in 10 minutes | 30 |
| `AMOUNT_UNUSUAL` | More than 5 times the sender's average, with at least 5 past payments | 35 |
| `NEW_ACCOUNT_LARGE` | Fewer than 5 past payments, and over 3000.00 | 30 |
| `JUST_UNDER_LIMIT` | Third or later payment of 4500.00 to 4999.99 in 24 hours | 35 |

0 to 39 points is `APPROVE`, 40 to 69 is `REVIEW`, 70 or more is `BLOCK`.

- **Safeguard:** a payment of 5000.00 or more that the new rules approve becomes `REVIEW`, with the extra reason `AMOUNT_AT_OR_OVER_LIMIT` and the same score.
- **Past payments** are those that fraud itself approved. The 10 minutes and the 24 hours count every attempt.
- Time is the time of the event, not the clock.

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

Each decision adds one row to `audit_log`: `APPROVE`, `REVIEW` or `BLOCK`, with IDs and codes only. `reason_code` holds every reason, separated by commas. `REPUBLISHED` is added when the saved decision was published on a later attempt. The first attempt may not have reached Kafka.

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
| `domain/`, `enums/` | The old rule, the new rules, money and transfers, in plain Python |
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
