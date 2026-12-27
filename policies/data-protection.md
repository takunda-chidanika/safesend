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
| Demo database | Removed on reset | Planned |
| AI inputs and outputs | 30 days | Planned |
| Technical logs | 14 days | Planned |
| Kafka events | 7 days | Planned |
| Events that were set aside (IDs and amounts) | 30 days | Planned |

## Controls

| Control | Proof | Status |
|---|---|---|
| Account numbers masked | Unit test on logs and API responses | Planned |
| No personal data sent to the AI | Test on the exact request | Planned |
| Separate database users | Test that cross-access fails | Planned |
| Clean-up job for expired data | Test with old records | Planned |
