# Wallet service

Owns the money. It accepts a payment by reserving the amount, saves the transfer as `PENDING` and tells the other services through Kafka. When the fraud decision arrives, it moves or releases the money.

> **No login yet.** Anyone on the Docker network can call this service, for any account. That is why it publishes no port. Do not publish one before the token and ownership checks exist.
>
> **Kafka has no login either.** Any container on the Docker network could publish a decision. The audit actor `fraud-service` is therefore assumed, not verified.

## API

| Call | Success | Errors |
|---|---|---|
| `POST /api/transfers` with an `Idempotency-Key` header | `202` and the transfer | `400`, `404`, `409`, `422` |
| `GET /api/transfers/{id}` | `200` | `404` |
| `GET /api/accounts/{id}` | `200` with balance, reserved and available | `404` |

```json
{ "senderAccountId": "11111111-1111-4111-8111-111111111111", "recipientAccountNumber": "1000000002", "amount": "100.00", "currency": "ZAR" }
```

- `API-Version: 1` chooses the version. Without the header it is 1, and an unknown version gets `400`. A breaking change becomes version 2 beside version 1.
- The key is 1 to 64 letters, digits, `-` or `_`. The same key with the same details returns the first transfer. A refused payment does not use up its key.
- Amounts are text with two decimals. A JSON number is refused.
- After a `500` or a timeout, send the same request with the same key.

Swagger UI is at `/swagger-ui/index.html` and the OpenAPI document at `/v3/api-docs`. No port is published, so on Linux open the container's own address:

```bash
echo "http://$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$(docker compose ps -q wallet)"):8080/swagger-ui/index.html"
```

"Try it out" sends real requests to the demo wallet.

## Fraud decisions

The wallet reads `transfer.scored` from Kafka. The event is described in `contracts/`.

| Decision | Money | Status |
|---|---|---|
| `APPROVE` | Moves to the recipient, with one debit and one credit in the ledger | `COMPLETED` |
| `BLOCK` | The reservation is released | `REJECTED` |
| `REVIEW` | Stays reserved | `IN_REVIEW` |

- A repeated event changes nothing. An event ID that was already used for another payment is an error while the payment is still `PENDING`. Another decision for a payment that is no longer `PENDING` changes nothing either.
- An event that cannot be applied is tried again without end, and holds back the later events in its partition. Look for `will be tried again` in the log, with the topic, partition and offset. Kafka deletes events after 7 days, so act before that.
- While Kafka is down the wallet starts and accepts payments. It settles them when Kafka is back.

The reasons are in `documentation/adr/0004-apply-each-decision-once.md`.

## Audit log

Every payment request adds one row to `audit_log`: accepted, replayed or refused, with IDs and codes only. So does every fraud decision: completed, rejected, in review, replayed or ignored.

- An accepted payment and its row are saved together, so neither exists without the other.
- A refused payment changes nothing, and its row is saved on its own. If that fails, the answer is `500` and not the refusal, so no refusal goes missing unnoticed.
- The actor of a request is `UNAUTHENTICATED` until there is a login. The actor of a decision is `fraud-service`.
- A decision and its row are saved together. One that is still being retried is only in the technical log, because nothing has been done yet.
- Not in it: malformed input, which goes to the technical log, and reads, because the screen polls them.
- Triggers refuse changes to `audit_log` and `ledger_entries`. They stop mistakes, not an attacker with the wallet's password: `wallet_user` owns the tables, so it could remove the triggers.

## Build and run

Needs Java 25 and Docker. Any other Java version is refused.

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 ./mvnw -B verify
```

From the repository root, start the stack and add two demo customers with 10000.00 each:

```bash
docker compose up -d --build --wait
docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U wallet_user -d wallet_db < infra/seed/wallet.sql
```

How events reach Kafka is in `documentation/adr/0003-outbox.md`.
