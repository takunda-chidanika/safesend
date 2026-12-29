# Case service

Shows analysts the payments that wait for a person, and the events that a service could not use. When fraud answers `REVIEW`, this service opens one case for that payment. Analysts can list the open cases, read one, and approve or reject the payment. The wallet then moves or releases the money.

> **Publish no port for this service.** There is no HTTPS, and health and the API documentation are open to anyone who can reach it. Analysts come in through the load balancer and a gateway, which open only the calls below. The main `README.md` shows them with `curl`.
>
> **Kafka has no login.** Any container on the `data` network could publish a decision, of fraud or of an analyst. The audit actor `fraud-service` is therefore assumed, not verified.

## API

| Call | Success | Errors |
|---|---|---|
| `GET /api/cases?status=OPEN` | `200`, the longest held payment first | `400`, `401`, `403`, `503` |
| `GET /api/cases/{id}` | `200` with all details and reasons | `400`, `401`, `403`, `404`, `503` |
| `POST /api/cases/{id}/resolve` | `200` with the decided case | `400`, `401`, `403`, `404`, `409`, `503` |
| `GET /api/set-aside-events` | `200`, see "Set-aside events of all services" | `400`, `401`, `403`, `503` |
| `POST /api/set-aside-events/{id}/replay`, without a body | `202` with the event | `400`, `401`, `403`, `404`, `503` |

```json
{ "decision": "APPROVE", "note": "The customer confirmed it by phone" }
```

- The list has at most 100 cases. `hasMore` says whether there are others. It shows no account or transfer IDs, because reading the list is not recorded.
- `heldSince` is when fraud sent the payment to a person, and it decides the order. `openedAt` is when this service opened the case. After a long stop the events are read side by side, so that order would say nothing about who waits longest.
- `status` is required. Only `OPEN` can be listed, and anything else gets `400`. A decided case can still be read by its ID.
- `score` is `null` when the old rule decided, because that rule has no score. A reason code that this service does not know is shown as it is.
- `summary` is in the answer for one case, and in the answer to a decision. It is `null` until there is one, and again at most 30 days later. See "The summary".
- Amounts are text with two decimals.
- `API-Version: 1` chooses the version. Without the header it is 1, and an unknown version gets `400`.

Swagger UI is at `/swagger-ui/index.html` and the OpenAPI document at `/v3/api-docs`.

## Deciding

- **`APPROVE` or `REJECT`, with a note of 1 to 500 characters, at least one of them visible.** Spaces around the note are removed. Numbers instead of text, and unknown fields, get `400`.
- **A decision is final**, because the money may already have moved. The database refuses a change as well.
- **Two analysts at once:** the case is locked, so the first one decides. The second waits and then gets `409` with the code `ALREADY_RESOLVED`.
- **After a `500`, a `503` or a timeout, send the same request again.** The same analyst with the same decision and note gets the same answer, and nothing happens twice. Another note or decision gets `409`.
- `200` means that the decision is saved, not that the wallet has already moved the money.

**A note with an account number is refused.** Account numbers have 10 digits, so this is refused:

| Refused | Example |
|---|---|
| 10 digits in a row, also next to letters | `1000000002` |
| Neighbouring groups that add up to 10 digits, with any number of spaces or hyphens between them | `1000 000 002`, `1000-000-002` |

- People often write long numbers in groups, so checking only for 10 digits in a row would miss them. A phone number such as `082 555 1234` is refused too, which is right, because it is personal data. Some harmless numbers next to each other are also refused, and the analyst can then write them apart, for example with a comma.
- A date such as `2026-12-27 14:30` is allowed. Numbers with 9 or 11 digits are too.
- This stops mistakes. It does not stop someone who hides a number, for example with dots or words.
- **A note is only in the table `case_notes`** and in the answer for that one case. It is never in the list, a log, an event or the audit log. A refused note is not repeated either.
- **A note cannot be deleted without its case**, because a decision without its reason proves nothing.
- The rules apply only when a note is written. A stored note is always shown as it is.

## Telling the wallet

The case, the note, the audit entry and the event `case.resolved` are saved in one transaction. The event waits in the table `outbox`, and a relay sends it to Kafka. So a decision is never lost while Kafka is down, and never sent if it was not saved.

- One relay is active at a time, even with several copies of this service. If it stops between sending and marking, the event is sent again with the same `eventId`, and the wallet ignores the repeat. If sending fails, the relay stops and tries the same event again. It never skips one.
- **A decision that was lost on the way is sent again.** The wallet asks again about a payment that still waits, and fraud then repeats its event. If that case was decided and the decision left more than an hour ago (`cases.resend-decision-after`), the relay sends the same event once more, with the same `eventId`. So a wallet that did get it ignores the repeat, and no money moves twice. A decision that still waits in the outbox is not touched.
- **Two events of one sender can leave in the other order.** The wallet prevents that for its own events with the lock on the sender's account, which does not exist here. It does no harm: each payment has one case and each case one event, so two events are always about two different payments.
- The event names the analyst's user ID, because the wallet's audit log needs it. It never says that a note exists.

The reasons are in `documentation/adr/0003-outbox.md` and `documentation/adr/0009-a-person-decides-held-payments.md`.

## The summary

A short text for the analyst: what happened, which rules fired and what to check. The fraud service writes it, from the reasons or with AI, and `writtenBy` says which. **It decides nothing, and nothing waits for it.** Without it, a case is opened and decided as usual, and health stays good.

- **A job fetches it after the case is saved.** Every 2 seconds it looks for open cases without a summary and asks for one at a time, with only the transfer ID. Asking while the case opens would hold up the events behind it.
- **It has a thread of its own.** The other timed jobs share one with the relay, so a slow summary there would delay the decisions on their way to the wallet.
- **One try takes at most 30 seconds:** 5 for the token and 25 for the answer. No database connection is held meanwhile.
- **After a failure that case waits** 5 seconds, then twice as long each time, up to 5 minutes. The other cases go on, and those that never failed come first. The waits are only in memory, so after a restart each case is asked for once more.
- **The answer is not trusted.** Its size, fields and lengths are checked before it is saved. A screen must show it as text, never as HTML.
- **Two copies of this service** may both ask. Fraud gives both the same text, and only the first one is saved, with one audit entry.
- **If the case is decided first, the summary is dropped.** So a decided case never shows a text that the analyst could not have seen.
- **A summary is kept for up to 30 days.** A job deletes it once its case is 29 days old, and older cases are not asked for. The job runs one minute after each start and then every hour. If it fails, the day between 29 and 30 leaves time for more tries. While the service is off, nothing is deleted. The case and the audit log stay.
- The log names the case and the kind of failure, such as `fraud answered 404` or `Keycloak gave no token`, never the text, the token or the secret.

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
| `FRAUD_URL` | Where the service asks for summaries |
| `SPRING_SECURITY_OAUTH2_CLIENT_PROVIDER_KEYCLOAK_TOKEN_URI` | Where it gets a token for itself |
| `SPRING_SECURITY_OAUTH2_CLIENT_REGISTRATION_FRAUD_CLIENT_SECRET` | The secret for that. In Compose it is `CASE_SERVICE_CLIENT_SECRET` |

Without the first two or the last three the service does not start. Keycloak and fraud themselves may be down.

**The service's own login is only for asking fraud.** Spring fetches the token, keeps it in memory and replaces it before it expires. After a `401` from fraud the token is thrown away, and the next try gets a new one. This opens no new way to log in here.

## How a case opens

The service reads `transfer.scored` from Kafka, in its own consumer group. So it gets every decision, and so does the wallet. The event is described in `contracts/`.

- **`REVIEW` opens a case.** `APPROVE` and `BLOCK` are skipped and leave no row. Of those events only the type, version and decision are checked.
- **One case per payment.** Kafka can deliver an event twice. The event ID, the case and the audit entry are saved in one transaction, and a unique key on the transfer decides if two arrive at once. A repeat changes nothing about the case. It can only make a lost decision leave again, see "Telling the wallet".
- **A contradiction makes the event wrong:** the same transfer with other details, or an event ID that was used for another transfer. `processed_events` keeps the transfer of each event ID to notice that. Another time in the event is not a contradiction: the payment is the same, so the case keeps its first time.
- A wrong event is set aside, see below. After any other failure the event is tried again without end.
- While Kafka is down the service starts and shows the cases that it has.

The reasons are the same as in `documentation/adr/0004-apply-each-decision-once.md`.

## Events that fail

| What went wrong | What happens |
|---|---|
| The event itself: `UNREADABLE_EVENT`, `DETAILS_DO_NOT_MATCH` or `EVENT_ID_REUSED` | Tried again after 1, 2 and 4 seconds, then set aside. The events behind it continue |
| Anything else: the database or Kafka is down, a time limit, a stored case that cannot be read, or an unknown error | Tried again without end, after 1 second at first and 30 at most. It holds back the later events in its partition |

Only the exception `WrongEvent` sets an event aside. An error that nobody expected holds payments up, which somebody notices, and does not quietly set them aside.

- **A `REVIEW` event that was set aside usually means that a held payment has no case.** No analyst sees it, and its money stays reserved until the cause is repaired. Then the event is run again, or the wallet asks fraud again by itself, at most a day later, and the case opens, see `documentation/adr/0015-ask-again-about-waiting-payments.md`. The next section finds such payments.
- **After a contradiction there can be a case.** With `DETAILS_DO_NOT_MATCH` the payment always has one, and its details may be the wrong ones. With `EVENT_ID_REUSED` it may have one too. The command in the next section does not list such a payment. The audit log shows it, see "Look up a refused event".
- An unreadable event is set aside even if it was an `APPROVE` or `BLOCK`, which need no case. Nobody can know.
- **Order:** the service writes `REFUSED` to the audit log, copies the event to `cases.dead-letter`, waits until Kafka confirms the copy, and only then moves on. If a step fails, the event is tried again from the start. It is never passed over without both.
- **Once:** `event_position`, such as `transfer.scored/3/17`, is unique in the audit log. After a stop at the wrong moment there can be a second copy, which is harmless, but never a second entry.
- **The copy** has the same key and value, byte for byte. Its headers name the original position, the reason and the time, never an error text. Kafka keeps it for 30 days.
- **In the log:** `is wrong, try` for each try, `was set aside` with position and reason, `could not be set aside`, and `will be tried again`. Never the content.
- **A Java `Error`**, such as no memory left, stops the listener that met it until the service is restarted. The event is neither set aside nor passed over. `/actuator/health` then answers `503`, so Docker shows `unhealthy`. There are two listeners, and one can stop while the other goes on. The name of the thread in the line `Stopping container due to an Error` says which one it was:

  | Thread in the log | Listener | What stops |
  |---|---|---|
  | `[ntainer#0-0-C-1]`, with a number from 0 to 5 before the `-C` | `transfer.scored` | No new cases. Held payments wait |
  | `[de-events-0-C-1]` | The three dead-letter topics | No new set-aside events in the list. Cases open as usual |

  Nothing restarts by itself: a person has to do that. While Kafka is only down, health stays good, because the service still runs and waits.
- While an outage lasts, act within 7 days. Kafka then deletes the waiting events.
- If Kafka is set up again with an empty disk, its positions start again at 0. A new wrong event can then have the position of an old one, and gets a copy but no entry of its own.

## Set-aside events of all services

The service also reads `wallet.dead-letter`, `cases.dead-letter` and `fraud.dead-letter`, from the oldest event, and saves each one in the table `set_aside_events`. So an analyst sees what is stuck, and can send it again under their own name after the cause was repaired.

```json
{ "events": [{ "id": "...", "service": "WALLET", "position": "transfer.scored/3/17", "reason": "UNKNOWN_TRANSFER",
    "setAsideAt": "2026-12-27T08:00:00.123Z", "status": "OPEN" }], "openCount": 1, "hasMore": false }
```

- **The list** has at most 50 events, the open ones first and then the newest. `openCount` counts all open ones. It never shows the content or a payment ID, because reading the list is not recorded.
- **`status`:** `OPEN` means that nobody asked to send it again, `SENDING` that somebody did, and `SENT` that Kafka has it. `SENT` does not mean that the service could use it. If the cause was not repaired, the event comes back as a new line with a new position.
- **Only the first click counts.** The click and its audit entry are saved in one transaction, and a later click gets the current state. A job then sends the event (`cases.replays.delay`), so a click also counts while Kafka is down.
- **It can still leave twice**, whenever Kafka may already have it but it is not marked as sent. Examples are a stop between sending and marking, a confirmation from Kafka that comes too late, a database that is down when the event should be marked, or two copies of this service that send it at the same moment. No money moves twice, because the `eventId` stays the same and a service ignores one that it has handled. An unreadable event may have no `eventId` that can be used. It is then refused twice, and comes back as two lines.
- **Exact bytes:** key and value are kept and sent as they were, also if they are not text or missing. The added headers are not sent. An event without a key can land on any partition.
- **The same event is saved once**, by its service, position and content. Two different contents at one position are two lines. Kafka stores one event at each position, so then one of them is false, or Kafka was set up again with an empty disk. Ask before sending either. `infra/kafka/dead-letters.sh` refuses both.
- **It has its own consumer group and thread**, so it cannot hold up the opening of cases. If it cannot save an event, it tries again without end. It never sets one aside, because that would go round in a circle. The job that sends has a thread of its own too, so it cannot hold up the analysts' decisions.
- **Headers are not trusted**, because Kafka has no login. Without exactly the agreed ones, or with a topic that this service does not read, an event is not saved. The log then says `Dead letter wallet.dead-letter/0/5 was not saved`, never the content. `dead-letters.sh list` shows it as `UNUSABLE HEADERS`.
- **At most 2 MB** for the key and for the value, as much as the topics take. A compressed event can be larger once it is unpacked. It is not saved either, and gets the same line in the log. Kafka's library has already unpacked it by then, so an event that unpacks to more than the whole memory would still stop the listener. No service here compresses its events.
- **If Kafka always refuses an event**, for example because it is too large for its topic, it stays `SENDING` and is tried again until it is deleted. The others go on.
- **Deleted after 29 days**, whatever their state, by a job like the one for summaries. If a consumer group is lost, the events come again from Kafka, but those already in the table are not added twice.
- **After going back to an older version, empty the table by hand.** The older version ignores it, so nobody would delete the events in time. `infra/kafka/dead-letters.sh list` still shows them while Kafka keeps them. The command:

  ```bash
  docker compose exec -T postgres psql -U case_user -d case_db -c 'TRUNCATE set_aside_events' < /dev/null
  ```

  When this version is back, it continues where it stopped reading, but only while Kafka still knows that place, by default for 7 days. After that it reads everything again that Kafka keeps, up to 30 days. If the table was emptied, events that were already sent then come back as `OPEN`. That is harmless, because sending one again moves no money twice.

## Find held payments without a case

A held payment has no case in two situations:

- **Its event was set aside**, and no other event opened a case. The money stays reserved until the cause is repaired. Then an analyst sends the event again, see "Set-aside events of all services", or the wallet asks fraud again by itself.
- **It was held for more than 7 days before this service first started.** Kafka has deleted its event. The wallet asks fraud again, at most a day later, and the case then opens.

ADR 0015 (`documentation/adr/0015-ask-again-about-waiting-payments.md`) explains how the wallet asks again. A payment that has no case for more than a day needs a person who looks for the cause.

This lists the transfer IDs of payments that wait for a person but have no case. Run it in Bash, from the root of the repository:

```bash
ids() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 -U "$1_user" -d "$1_db" -qtAc "$2" < /dev/null; }
held=$(ids wallet "SELECT id FROM transfers WHERE status = 'IN_REVIEW'") \
  && cases=$(ids case 'SELECT transfer_id FROM cases') \
  && comm -23 <(sort <<< "$held") <(sort <<< "$cases") \
  && echo 'Checked. Every ID above has no case.'
```

- No service reads another's database here. You ask each database as its own user, and your computer compares the two lists.
- Without the last line the check failed, and an empty list means nothing.
- A payment held a moment ago can be in the list until its event is read. Run it again after a minute.
- It cannot find a payment that has a case with wrong details. Look at the refused events for that.

### Look up a refused event

`event_position` in the audit log is the same position as in the technical log and in the headers of the copy. This lists every refused event, with the case that has the same correlation ID:

```bash
docker compose exec -T postgres psql -U case_user -d case_db -c "
  SELECT a.occurred_at, a.event_position, a.reason_code, a.correlation_id, c.id AS case_id, c.status
  FROM audit_log a LEFT JOIN cases c ON c.correlation_id = a.correlation_id
  WHERE a.action = 'READ_EVENT' ORDER BY a.id" < /dev/null
```

- For one event, add `AND a.event_position = 'transfer.scored/3/17'`. To find everything about one payment, search `audit_log` by its `correlation_id`.
- **`DETAILS_DO_NOT_MATCH`:** compare the case with the payment in the wallet before anybody decides about it. The entry does not say which details differ, because the audit log holds no amounts.
- **An empty `case_id` does not prove that there is no case.** The correlation ID comes from the refused event and can be wrong too. If the event had no readable one, it is calculated from the position and matches nothing.

## Audit log

| Action | Result | Actor |
|---|---|---|
| `OPEN_CASE` | `OPENED` or `REPLAYED` | `fraud-service` |
| `READ_CASE` | `ALLOWED`, or `REFUSED` with `CASE_NOT_FOUND` | The analyst's user ID |
| `RESOLVE_CASE` | `APPROVED`, `REJECTED` or `REPLAYED`, or `REFUSED` with `CASE_NOT_FOUND` or `ALREADY_RESOLVED` | The analyst's user ID |
| `RESEND_DECISION` | `RESENT` | `case-service` |
| `ADD_SUMMARY` | `ADDED` | `case-service` |
| `READ_EVENT` | `REFUSED` with the reason and `event_position` | `case-service` |
| `REPLAY_EVENT` | `REQUESTED` for the first click, `REPLAYED` for a later one, or `REFUSED` with `EVENT_NOT_FOUND` | The analyst's user ID |
| `LIST_CASES`, `READ_CASE`, `RESOLVE_CASE`, `LIST_SET_ASIDE_EVENTS`, `REPLAY_EVENT` or `OTHER` | `REFUSED` with `WRONG_ROLE` or `CONFLICTING_ROLES` | The caller's user ID |

- **Reading a case is recorded before it is shown**, because staff then see someone else's payment. If the entry cannot be saved, the answer is `500` and not the case.
- A decision and its entry are saved together. If the entry cannot be saved, nothing is decided.
- `RESEND_DECISION` is saved together with the `OPEN_CASE` entry of the repeat that caused it. It says that the decision will be sent again, not that the wallet has it.
- A summary and its entry are saved together too. The entry never holds the text.
- A refusal that cannot be recorded is also a `500`, never access.
- Entries about an existing case carry the payment's correlation ID, so everything about one payment can be found together.
- `READ_EVENT` is an event that was set aside. Its `entity_id` is calculated from the position, because the event may have no readable ID. An event that is still being tried again is only in the technical log.
- `REPLAY_EVENT` has the ID of the row in `set_aside_events` as its `entity_id`. It cannot have `event_position`, because that is unique and belongs to the entry of the refusal. The row is deleted after 29 days, but the `correlation_id` stays, and is the same as in the `READ_EVENT` entry of the service that refused the event.
- Not in it: both lists, saving a set-aside event, sending it after the click, malformed input, requests without a valid token, tries that gave no summary, and the deletion of old summaries and set-aside events. Those go to the technical log.
- Triggers refuse changes to `audit_log`. They stop mistakes, not an attacker with the service's password: `case_user` owns the table, so it could remove the triggers.

## Build and test

Needs Java 17 and Docker. Any other Java version is refused.

```bash
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -B verify
```

Do not copy code from the wallet without checking it. The compiler refuses newer Java, such as virtual threads.
