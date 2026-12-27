# Wallet service

Owns the money. It accepts a payment by reserving the amount, saves the transfer as `PENDING` and tells the other services through Kafka. When the decision of fraud or of an analyst arrives, it moves or releases the money.

> **Publish no port for this service.** Every call needs a customer's token, but there is no HTTPS, and health and the API documentation are open to anyone who can reach the wallet. Only the load balancer has a port, and it does not open those pages.
>
> **Kafka has no login.** Any container on the `data` network could publish a decision: PostgreSQL, fraud, the case service, Keycloak and the wallet itself. The audit actor of a decision, `fraud-service` or the analyst's user ID, is therefore assumed, not verified.

## API

| Call | Success | Errors |
|---|---|---|
| `POST /api/transfers` with an `Idempotency-Key` header | `202` and the transfer | `400`, `401`, `403`, `404`, `409`, `422`, `503` |
| `GET /api/transfers/{id}` | `200` | `400`, `401`, `403`, `404`, `503` |
| `GET /api/accounts/{id}` | `200` with balance, reserved and available | `400`, `401`, `403`, `404`, `503` |

```json
{ "senderAccountId": "11111111-1111-4111-8111-111111111111", "recipientAccountNumber": "1000000002", "amount": "100.00", "currency": "ZAR" }
```

- `API-Version: 1` chooses the version. Without the header it is 1, and an unknown version gets `400`. A breaking change becomes version 2 beside version 1.
- The key is 1 to 64 letters, digits, `-` or `_`. The same key with the same details returns the first transfer. A refused payment does not use up its key.
- Amounts are text with two decimals. A JSON number is refused.
- After a `500`, a `503` or a timeout, send the same request with the same key.

Swagger UI is at `/swagger-ui/index.html` and the OpenAPI document at `/v3/api-docs`. The load balancer does not open them, so on Linux open the container's own address:

```bash
echo "http://$(docker inspect -f '{{range .NetworkSettings.Networks}}{{println .IPAddress}}{{end}}' "$(docker compose ps -q wallet)" | head -n 1):8080/swagger-ui/index.html"
```

The pages open without a token. "Try it out" sends real requests to the demo wallet, so without a token it gets `401`.

## Login

Keycloak logs people in. The wallet checks each token itself and trusts no user ID from a header or body.

| Check | Otherwise |
|---|---|
| Signed by Keycloak with RS256, not expired, right issuer, audience `safesend-api`, and a user ID | `401` |
| Role `customer` | `403` |
| The account, or the sender's account of the transfer, belongs to this user | `404` |

- Someone else's account gives the same `404` as one that does not exist, because a `403` would confirm that it is real. A recipient can be anyone, by account number, but cannot read the transfer.
- Any other address, also a new endpoint, needs a customer's token by default. Only `/actuator/health` and the API documentation are open.
- The wallet starts without Keycloak. Keys that it already has stay in use while Keycloak is down. Without any keys the answer is `503`. A wallet that started while Keycloak was stopped can keep answering `503` for about 10 seconds after Keycloak is healthy again, because Java remembers for a short time that the name `keycloak` was not found.
- A token counts for one minute after it expires, in case the clocks differ.

| Setting | Value |
|---|---|
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | The name of Keycloak inside the token, which is the browser's address. The wallet only compares it |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` | Where the wallet fetches the public keys, inside the Docker network |

Without either one the wallet does not start.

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

## Analyst decisions

The wallet reads `case.resolved` from Kafka in the same way, with the same locks, checks and endless retries. The case service sends it, see `documentation/adr/0009-a-person-decides-held-payments.md`.

| Decision | Money | Status |
|---|---|---|
| `APPROVE` | Moves to the recipient, with one debit and one credit in the ledger | `COMPLETED` |
| `REJECT` | The reservation is released | `REJECTED` |

- It counts for a payment that is `PENDING` or `IN_REVIEW`. The two topics have no order between them, so an analyst's decision can arrive before fraud's. Fraud's late decision is then ignored.
- A finished payment never changes again. Fraud still decides only about a `PENDING` payment, so a second fraud decision cannot end a wait that belongs to a person.
- An event ID that was used before is an error while the payment is `PENDING` or `IN_REVIEW`. A true repeat would find the payment finished. Skipping the event would leave the money reserved without anyone noticing.
- Each topic has its own six threads. A bad event in one topic does not hold back the other.
- If Kafka deletes an analyst's decision after 7 days of failed attempts, the payment stays unfinished and its money reserved.

## Audit log

Every payment request adds one row to `audit_log`: accepted, replayed or refused, with IDs and codes only. So does every decision that arrives: completed, rejected, in review, replayed or ignored. The action is `APPLY_FRAUD_DECISION` or `APPLY_ANALYST_DECISION`.

- An accepted payment and its row are saved together, so neither exists without the other.
- A refusal changes nothing, and its row is saved on its own. If that fails, the answer is `500` and not the refusal, so no refusal goes missing unnoticed.
- The actor of a request is the user ID from the token. Rows from before the login say `UNAUTHENTICATED`. The actor of a decision is `fraud-service`, or the analyst's user ID from the event.
- Using or reading someone else's account or transfer is recorded as `NOT_OWNER`, and a missing role as `WRONG_ROLE`.
- A decision and its row are saved together. One that is still being retried is only in the technical log, because nothing has been done yet.
- Not in it: malformed input and requests without a valid token, which go to the technical log, and reads that are allowed or find nothing, because the screen polls them.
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
