# Data protection policy

## Rules

1. Use invented data only. Never copy real customer, employer or client data into the repository, database, tests, prompts or screenshots.
2. Collect only what a feature needs.
3. Each service keeps its own data. No service reads another service's database.
4. Show and log account numbers with the last four digits only.
5. Never log tokens, passwords, full request bodies or AI keys.
6. Kafka events carry IDs and amounts, never names or contact details.

## Classes

| Class | Examples | Handling |
|---|---|---|
| Public | Documentation, event schemas | Can be shared once the repository is public |
| Internal | Invented transfers, scores | Stays in the demo |
| Secret | Passwords, keys, tokens | `.env` or a secrets manager only |
| Not allowed | Real personal or payment data | Must not enter the project |

## Retention

| Data | Limit | Status |
|---|---|---|
| Demo database | Removed on reset | Command in `README.md`, no automatic test |
| Analysts' notes | Until the demo is reset, together with their case | Command in `README.md`, no automatic test |
| AI inputs and outputs | 30 days while the services run | Done: `test_ai_summary.py` and `test_summary_store.py` in the fraud service, `SummaryServiceTest` in the case service |
| Technical logs | 14 days | Planned |
| Kafka events | 7 days, up to a day longer, while the services run | Done: settings checked by `infra/check_platform.sh` |
| Events that were set aside (IDs and amounts) | 30 days, the copy in Kafka up to a day longer, while the services run | Done: settings checked by `infra/check_platform.sh`, and the copy in the case service by `SetAsideApiTest` |

## Controls

| Control | Proof | Status |
|---|---|---|
| Account numbers masked | `TransferApiTest` and `OwnListsTest` in the wallet, and the service logs in `infra/demo/smoke.sh` | Done for our own services and the load balancer. The logs of PostgreSQL, Kafka and Keycloak are not checked for this |
| No personal data sent to the AI | Tests in the fraud service: `test_ai_answer.py` lists every field, `test_openai_model.py` checks the whole request | Done, never tried with the real AI |
| Separate database users | `infra/check_platform.sh` tests that cross-access fails | Done |
| Clean-up job for expired data | Tests with old records: `test_summary_store.py`, `test_ai_summary.py`, `SummaryServiceTest`, `SetAsideApiTest` | Partly: AI records, summaries and set-aside events. Events that were already sent stay in the outbox until the demo is reset |
