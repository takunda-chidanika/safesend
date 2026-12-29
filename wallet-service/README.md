# Wallet service

Owns the money. It accepts a payment by reserving the amount, saves the transfer as `PENDING` and tells the other services through Kafka. When the decision of fraud or of an analyst arrives, it moves or releases the money.

> **Publish no port for this service.** Every call needs a customer's token, but there is no HTTPS, and health and the API documentation are open to anyone who can reach the wallet. Only the load balancer has a port, and it does not open those pages.
>
> **Kafka has no login.** Any container on the `data` network could publish a decision: PostgreSQL, fraud, the case service, Keycloak and the wallet itself. The audit actor of a decision, `fraud-service` or the analyst's user ID, is therefore assumed, not verified.

## API

| Call | Success | Errors |
|---|---|---|
| `POST /api/transfers` with an `Idempotency-Key` header | `202` and the transfer | `400`, `401`, `403`, `404`, `409`, `422`, `503` |
| `GET /api/transfers` | `200` with the newest 20 payments, and `hasMore` | `400`, `401`, `403`, `503` |
| `GET /api/transfers/{id}` | `200` | `400`, `401`, `403`, `404`, `503` |
| `GET /api/accounts` | `200` with every own account, ordered by number | `400`, `401`, `403`, `503` |
| `GET /api/accounts/{id}` | `200` with balance, reserved and available | `400`, `401`, `403`, `404`, `503` |

```json
{ "senderAccountId": "11111111-1111-4111-8111-111111111111", "recipientAccountNumber": "1000000002", "amount": "100.00", "currency": "USD" }
```

- `API-Version: 1` chooses the version. Without the header it is 1, and an unknown version gets `400`. A breaking change becomes version 2 beside version 1.
- The key is 1 to 64 letters, digits, `-` or `_`. The same key with the same details returns the first transfer. A refused payment does not use up its key.
- Amounts are text with two decimals. A JSON number is refused.
- The list of payments shows sent ones in every status, and received ones only once they are `COMPLETED`. Otherwise a recipient would learn that a payment is being checked, or was refused. `hasMore` does not count hidden ones either.
- `occurredAt` is when a sent payment was requested, or when the money of a received one arrived, taken from the ledger. The time of the request would show the recipient that a payment was held.
- `direction` is `SENT` or `RECEIVED`, and `accountId` is the customer's own account. A payment between two accounts of one customer appears twice, once in each direction.
- The list is ordered by `occurredAt`, newest first, and payments of the same moment by ID.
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

- A repeated event changes nothing. An event ID that was already used for another payment makes the event wrong while the payment is still `PENDING`. Another decision for a payment that is no longer `PENDING` changes nothing either.
- A wrong event is set aside, see below. After any other failure the event is tried again without end.
- While Kafka is down the wallet starts and accepts payments. It settles them when Kafka is back.

The reasons are in `documentation/adr/0004-apply-each-decision-once.md`.

## Analyst decisions

The wallet reads `case.resolved` from Kafka in the same way, with the same locks, checks and rules for failures. The case service sends it, see `documentation/adr/0009-a-person-decides-held-payments.md`.

| Decision | Money | Status |
|---|---|---|
| `APPROVE` | Moves to the recipient, with one debit and one credit in the ledger | `COMPLETED` |
| `REJECT` | The reservation is released | `REJECTED` |

- It counts for a payment that is `PENDING` or `IN_REVIEW`. The two topics have no order between them, so an analyst's decision can arrive before fraud's. Fraud's late decision is then ignored.
- A finished payment never changes again. Fraud still decides only about a `PENDING` payment, so a second fraud decision cannot end a wait that belongs to a person.
- An event ID that was used before makes the event wrong while the payment is `PENDING` or `IN_REVIEW`. A true repeat would find the payment finished. Ignoring the event as a repeat would leave the money reserved without anyone noticing.
- Each topic has its own six threads. A wrong event in one topic does not hold back the other.

## Events that fail

| What went wrong | What happens |
|---|---|
| The event itself: `UNREADABLE_EVENT`, `UNKNOWN_TRANSFER`, `DETAILS_DO_NOT_MATCH` or `EVENT_ID_REUSED` | Tried again after 1, 2 and 4 seconds, then set aside. The events behind it continue |
| Anything else: the database or Kafka is down, a time limit, a balance that would get too large, or an unknown exception | Tried again without end, after 1 second at first and 30 at most. It holds back the later events in its partition |

Only the exception `WrongEvent` sets an event aside. An exception that nobody expected holds payments up, which somebody notices, and does not quietly set them aside.

**A Java `Error` is different**, such as a `StackOverflowError` or no memory left. The event is not set aside, but Spring stops all six threads of that topic instead of trying again. The log says `Stopping container due to an Error`, `/actuator/health` answers `503`, and Docker shows the wallet as `unhealthy`. The wallet still accepts payments. Nothing restarts it by itself, so restart it after the cause is repaired. While only Kafka is down, health stays `200`, because the listeners still run and wait.

- **Order:** the wallet writes `REFUSED` to the audit log, copies the event to `wallet.dead-letter`, waits until Kafka confirms the copy, and only then moves on. If a step fails, the event is tried again from the start. It is never passed over without both.
- **Once:** `event_position`, such as `transfer.scored/3/17`, is unique in the audit log. After a stop at the wrong moment there can be a second copy, which is harmless, but never a second entry.
- **The copy** has the same key and value, byte for byte. Its headers name the original position, the reason and the time, never an error text. Kafka keeps it for 30 days.
- **The payment does not change.** Its money stays reserved until the cause is repaired and the event is run again, or until the wallet has asked fraud again, see below.
- **In the log:** `is wrong, try` for each try, `was set aside` with position and reason, `could not be set aside`, and `will be tried again`. Never the content. Nobody is told, so somebody has to look.
- While an outage lasts, act within 7 days. Kafka then deletes the waiting events. The next section brings back fraud's decisions. It brings back those of analysts too, because the case service then sends them again. That can take about a day.
- If Kafka is set up again with an empty disk, its positions start again at 0. A new wrong event can then have the position of an old one, and gets a copy but no entry of its own.

## Payments that wait too long

If an event is lost for good, its payment would wait forever. So once a minute the wallet looks for such payments, and sends their original `transfer.requested` again, at most 100 at a time. Fraud then publishes the decision that it saved, and every service ignores what it has already done.

| Setting | Default | Meaning |
|---|---|---|
| `wallet.resend.delay` | `1m` | How often the wallet looks |
| `wallet.resend.pending-after` | `1h` | The first time for a `PENDING` payment, counted from the last sending |
| `wallet.resend.in-review-after` | `24h` | The first time for an `IN_REVIEW` payment |
| `wallet.resend.again-after` | `24h` | Every later time, for both |

- An event that Kafka has not confirmed yet is never touched, and neither is a finished payment.
- `outbox.resends` counts how often a payment was sent again. From the third time on, the log has a warning with the ID of a payment that is still `PENDING`: `still waits`. There is none for `IN_REVIEW`, because such a payment may only wait for a person. Then look for the cause, for example with `infra/kafka/dead-letters.sh`.
- As environment variables, the names have no hyphens, such as `WALLET_RESEND_PENDINGAFTER=30s`.
- The search and the relay each have their own thread, so neither holds up the other.

The reasons and limits are in `documentation/adr/0015-ask-again-about-waiting-payments.md`.

## Audit log

Every payment request adds one row to `audit_log`: accepted, replayed or refused, with IDs and codes only. So does every decision that arrives: completed, rejected, in review, replayed or ignored. The action is `APPLY_FRAUD_DECISION` or `APPLY_ANALYST_DECISION`.

- An accepted payment and its row are saved together, so neither exists without the other.
- A refusal changes nothing, and its row is saved on its own. If that fails, the answer is `500` and not the refusal, so no refusal goes missing unnoticed.
- The actor of a request is the user ID from the token. Rows from before the login say `UNAUTHENTICATED`. The actor of a decision is `fraud-service`, or the analyst's user ID from the event.
- Using or reading someone else's account or transfer is recorded as `NOT_OWNER`, and a missing role as `WRONG_ROLE`.
- A decision and its row are saved together. One that is still being retried is only in the technical log, because nothing has been done yet.
- An event that was set aside has the actor `wallet-service`, the action `READ_EVENT`, the outcome `REFUSED`, the reason and its position. `entity_id` is calculated from the position, because the event may have no readable ID.
- A payment that is sent again has the actor `wallet-service`, the action `RESEND_TRANSFER`, the outcome `RESENT` and the correlation ID of its first request. It is saved together with the change in the outbox.
- Not in it: malformed input and requests without a valid token, which go to the technical log, and reads that are allowed, find nothing or list what is your own, because the screen polls them.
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
