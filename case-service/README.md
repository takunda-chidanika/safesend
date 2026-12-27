# Case service

Shows analysts the payments that wait for a person. When fraud answers `REVIEW`, this service opens one case for that payment. Analysts can list the open cases and read one.

> **Not in Docker Compose yet, and a case cannot be decided yet.** Approving and rejecting comes next, and then the gateway and Compose. Until then the money of a held payment stays reserved.
>
> **Publish no port for this service.** There is no HTTPS, and health and the API documentation are open to anyone who can reach it.
>
> **Kafka has no login.** Any container on the `data` network could publish a decision. The audit actor `fraud-service` is therefore assumed, not verified.

## API

| Call | Success | Errors |
|---|---|---|
| `GET /api/cases?status=OPEN` | `200`, the longest held payment first | `400`, `401`, `403`, `503` |
| `GET /api/cases/{id}` | `200` with all details and reasons | `400`, `401`, `403`, `404`, `503` |

- The list has at most 100 cases. `hasMore` says whether there are others. It shows no account or transfer IDs, because reading the list is not recorded.
- `heldSince` is when fraud sent the payment to a person, and it decides the order. `openedAt` is when this service opened the case. After a long stop the events are read side by side, so that order would say nothing about who waits longest.
- `status` is required. `OPEN` is the only status so far, and anything else gets `400`.
- `score` is `null` when the old rule decided, because that rule has no score. A reason code that this service does not know is shown as it is.
- Amounts are text with two decimals.
- `API-Version: 1` chooses the version. Without the header it is 1, and an unknown version gets `400`.

Swagger UI is at `/swagger-ui/index.html` and the OpenAPI document at `/v3/api-docs`.

## Login

Keycloak logs people in. This service checks each token itself, with the same checks as the wallet. They are copied, because services share only `contracts/`.

| Check | Otherwise |
|---|---|
| Signed by Keycloak with RS256, not expired, right issuer, audience `safesend-api`, and a user ID | `401` |
| Role `analyst` | `403` |
| Not also the role `customer` | `403` |

- **Nobody can be both.** Otherwise an analyst could decide about their own payment. A person with two separate logins is not noticed.
- Any other address, also a new endpoint, needs an analyst's token by default. Only `/actuator/health` and the API documentation are open.
- The service starts without Keycloak. Keys that it already has stay in use while Keycloak is down. Without any keys the answer is `503`.

| Setting | Value |
|---|---|
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | The name of Keycloak inside the token. The service only compares it |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` | Where the service fetches the public keys, inside the Docker network |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Its own database, `case_db` |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | Kafka |

Without the first two the service does not start.

## How a case opens

The service reads `transfer.scored` from Kafka, in its own consumer group. So it gets every decision, and so does the wallet. The event is described in `contracts/`.

- **`REVIEW` opens a case.** `APPROVE` and `BLOCK` are skipped and leave no row. Of those events only the type, version and decision are checked.
- **One case per payment.** Kafka can deliver an event twice. The event ID, the case and the audit entry are saved in one transaction, and a unique key on the transfer decides if two arrive at once. A repeat changes nothing.
- **A contradiction is an error:** the same transfer with other details, or an event ID that was used for another transfer. `processed_events` keeps the transfer of each event ID to notice that. Another time in the event is not a contradiction: the payment is the same, so the case keeps its first time.
- **An event that cannot be used is tried again without end**, and holds back the later events in its partition. Skipping it would hide a held payment from everyone. Look for `will be tried again` in the log, with the topic, partition and offset, never the content. Kafka deletes events after 7 days, so act before that.
- While Kafka is down the service starts and shows the cases that it has.

The reasons are the same as in `documentation/adr/0004-apply-each-decision-once.md`.

## Audit log

| Action | Result | Actor |
|---|---|---|
| `OPEN_CASE` | `OPENED` or `REPLAYED` | `fraud-service` |
| `READ_CASE` | `ALLOWED`, or `REFUSED` with `CASE_NOT_FOUND` | The analyst's user ID |
| `LIST_CASES`, `READ_CASE` or `OTHER` | `REFUSED` with `WRONG_ROLE` or `CONFLICTING_ROLES` | The caller's user ID |

- **Reading a case is recorded before it is shown**, because staff then see someone else's payment. If the entry cannot be saved, the answer is `500` and not the case.
- A refusal that cannot be recorded is also a `500`, never access.
- Entries about an existing case carry the payment's correlation ID, so everything about one payment can be found together.
- Not in it: the list, malformed input, and requests without a valid token. Those go to the technical log.
- Triggers refuse changes to `audit_log`. They stop mistakes, not an attacker with the service's password: `case_user` owns the table, so it could remove the triggers.

## Build and test

Needs Java 17 and Docker. Any other Java version is refused.

```bash
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -B verify
```

Do not copy code from the wallet without checking it. The compiler refuses newer Java, such as virtual threads.
