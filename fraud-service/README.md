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

## Comparing the old and the new rules

`app/service/comparison_service.py` works out how often both sets of rules agree, and lists the newest 100 payments where they differ. `GET /api/fraud/comparison` answers with it, for analysts only.

- **Compared** are the old decision and the new rules' **own** decision, before the safeguard. Otherwise the safeguard would hide the payments that the new rules alone would approve. `BLOCK` against `REVIEW` is a difference too.
- **Not compared**, but counted: payments decided in `LEGACY`, and those where the new rules failed.
- **One moment:** the numbers and the list are read in one `REPEATABLE READ` transaction. Otherwise a payment saved between the two queries would be in the list but not in the numbers.
- **Scoring does not wait for it:** a comparison uses two database connections of its own and gives up after 3 seconds, or 5 if PostgreSQL stops answering. Both still share one PostgreSQL.
- It contains no account or payment IDs, and reading it is not in the audit log.
- It counts every payment each time, so it gets slower as they add up. With very many it would always give up.

## Who may read the comparison

Each call needs an access token from Keycloak. PyJWT checks it, and we have no token code of our own: signature `RS256`, issuer, audience `safesend-api` and expiry. The user ID must be a UUID, and the role `analyst` without `customer`.

| Answer | When |
|---|---|
| `401` | No valid token. The answer does not say what is wrong with it |
| `403` | Wrong role, or both roles. This is in the audit log |
| `503` | Keycloak's keys or the database cannot be reached, or a refusal could not be recorded |

- **Keycloak's keys** are kept, and fetched again after 5 minutes or for an unknown key name, but at most once every 5 seconds. So a new key can be refused for up to 5 seconds.
- **While Keycloak is down**, known keys stay in use for up to 55 minutes. Without keys nobody gets in.
- **Scoring does not wait for Keycloak.** One thread of its own fetches the keys.
- `/health` and the description `/openapi.json` need no login, as in the other services. FastAPI's pages `/docs` and `/redoc` are off, because they load scripts from the internet. Every other address answers `404`.

The reasons are in `documentation/adr/0013-comparing-the-fraud-rules.md`.

## The summary of a held payment

`POST /api/fraud/summaries` with `{"transferId": "..."}` answers with a short text for the analyst: what happened, why, and what to look at. The rules in `app/domain/case_summary.py` put it together. If the AI is switched on, it writes the text instead, see [The AI](#the-ai). Neither says what to decide.

- **Only for our own services:** the token needs the role `internal`, without `customer` or `analyst`. The gateway has no route to this address.
- **Only the reasons that really decided** are in it. In `SHADOW` that is the old check, which has no score.
- **The history is the one of that moment.** The query is the one of scoring, but it ends where this payment was decided (`decided_at`). Later payments change nothing.
- **The limit of that:** it is what scoring saw as long as payments are saved in the order of `decided_at`. That is not so if the clock is set back, if the old rule saves another payment of the sender at the same moment, or for the demo payments of `infra/seed/rules-fraud.sql`, which are added later with dates in the past. Then the text of a summary can be a little wrong, but never a decision.
- **"Automatically approved"** means approved by this service. It does not know which held payments a person released later.
- **Written once:** `summaries` has one row per payment, saved in one transaction with its audit entry. If two requests arrive at the same moment, PostgreSQL lets one save, and both get that summary.
- **Gone within 30 days:** a job deletes what is older than 29 days. It runs a minute after the start and then every 23 hours, so no row reaches 30 days. After a failure it tries again in an hour. A row can only live longer if the job keeps failing or the service is off. The audit log stays.
- **Scoring does not wait for it:** summaries have two database connections of their own, and each step gives up after 3 seconds.

| Answer | When |
|---|---|
| `400` | The body is not exactly the agreed one |
| `401` | No valid token |
| `403` | Wrong role, or also a customer or an analyst. This is in the audit log |
| `404` | The payment is unknown, or was never held for review |
| `503` | Keycloak's keys or the database cannot be reached, or a refusal could not be recorded |

## The AI

It is off, and without `OPENAI_API_KEY` its library is not even loaded. **It has never been tried with the real provider.** Before you switch it on, all 10 cases must pass, see `evaluation/README.md`.

1. **Turn:** one call at a time. When a request gets its turn, it first looks again whether there is a summary by now. So several requests for one payment lead to one call. Two copies of the service could make two, but only one summary is saved.
2. **Question:** `prompt_input()` in `app/domain/ai_prompt.py` names every field that is sent: amount, currency, score, the rules with their explanations, and the history totals. `app/client/openai_model.py` never gets the payment's ID.
3. **Limit:** 20 seconds from the start of the request, with the wait for the turn and one repeat. With less than 5 seconds left there is no call and no record.
4. **Checks:** `app/domain/ai_answer.py`, see the table. A text that fails is never repaired.
5. **Record:** one row in `ai_calls`, also after a failure. If it cannot be saved, the AI's text is not used.
6. **After any problem** the plain summary is saved. Once a summary is saved, the AI is not asked about this payment again.

| `result` in `ai_calls` | Meaning |
|---|---|
| `USED` | The text is good |
| `REFUSED`, `CUT_OFF`, `EMPTY` | No complete answer |
| `TOO_SLOW`, `NO_CONNECTION` | No answer in time, or no network |
| `KEY_REFUSED`, `LIMIT_REACHED`, `PROVIDER_ERROR` | Wrong key. Too many calls or no credit. Any other error |
| `UNREADABLE`, `OUTSIDE_LIMITS` | Not the agreed form. Too long, too many points, or an empty part |
| `WRONG_RULES` | A rule is missing, invented or doubled |
| `NOT_PLAIN_TEXT` | A link, HTML, Markdown, a line break or anything outside ASCII |
| `INVENTED_NUMBER` | A number that is not in the values that were sent, a percentage, or a number as a word, even "one" |
| `ADVICE` | Words such as approve, reject, should or suspicious. Only "automatically approved payments" and "never approved automatically" are allowed |

- **What the checks cannot see:** a number that was sent but is used for the wrong thing, words such as "no" or "many", and a wrong statement or advice in words that are not on the lists. So the case page shows the rules beside the text, in a part of its own.
- **If the caller gives up**, the summary is still saved, and the next request gets it. The case service waits 25 seconds and asks again later.
- **Variables that the library reads by itself**, such as `OPENAI_BASE_URL` or `OPENAI_CUSTOM_HEADERS`, do not change what is sent, where to, or with which key. A test sets them.
- **If PostgreSQL fails between the answer and the saving**, there is no summary. The case service asks again, and a second call is paid for. If the record could not be saved either, there is none of the first call.
- **If the service stops during a call**, there is no record of that call.
- **The daily job** deletes the records after 29 days, like the summaries, also when the AI is off again.
- **The log** has only the kind of a problem. The text of a library's error can repeat a part of the key.
- **To change the model or the prompt**, raise `PROMPT_VERSION`, run the 10 cases, and then update the test that knows the old prompt.

The reasons are in `documentation/adr/0014-an-ai-writes-the-summary.md`.

## What happens to each event

1. Check it against the contract.
2. Save the decision, the history row and the audit entry in one transaction.
3. Publish the event and wait for Kafka to confirm.
4. Commit the offset.

- A repeated event publishes the saved decision, always with the same `eventId`. It is never decided twice.
- If Kafka or the database is down, the service keeps trying to connect.

The reasons are in `documentation/adr/0005-save-publish-commit.md`.

## When an event cannot be processed

Only its partition waits. The log says `will be tried again`, with the topic, partition and offset. The one exception is a copy that Kafka does not confirm, for example because `fraud.dead-letter` does not exist: then every attempt can hold up all partitions for up to 15 seconds. So create the topics before starting this version.

| What went wrong | What happens |
|---|---|
| **The event itself is wrong** | Three more tries, after 1, 2 and 4 seconds. Then it is set aside, and the payments behind it continue |
| **Anything else**, such as a database or Kafka that is down, a time limit or an unknown error | Tried again without end, after 1 second and later every 30. **Never set aside.** Kafka deletes events after 7 days, so act before that |

Only two things count as a wrong event. Everything the code does not name is an outage.

| Reason | Meaning |
|---|---|
| `UNREADABLE_EVENT` | It does not follow the contract |
| `DETAILS_DO_NOT_MATCH` | The payment already has a decision, but with other accounts or another amount |

Setting aside has three steps, always in this order:

1. Write `REFUSED` to `audit_log`, once per event.
2. Copy the event to `fraud.dead-letter`, and wait for Kafka to confirm. Key and value stay byte for byte the same. The headers say where it was, why it was refused and when.
3. Commit the offset. The log says `was set aside`, with the position and the reason.

- If step 1 or 2 fails, the event stays where it is and is tried again without end. It is never passed over without both.
- If the service stops between 2 and 3, there can be a second copy, but never a second audit entry.
- An outage between the tries does not count as a try. After a restart or a rebalance the count starts again.
- The payment then has no decision from this event. If it had none before, its money stays reserved until the cause is repaired and the event comes again. `infra/kafka/dead-letters.sh` lists these events and runs them again. The wallet also sends the event again by itself, at first after an hour and then once a day, see `documentation/adr/0015-ask-again-about-waiting-payments.md`.
- Copies may be up to 2 MB, because the headers make an event larger than it was.

The reasons are in ADR 0010.

## Health

`GET /health` on port 8000 answers `200` while the consumer is reading, otherwise `503`. During a database outage it stays `200`: the consumer runs, and each event waits for its next try.

## Audit log

Each decision adds one row to `audit_log`: `APPROVE`, `REVIEW` or `BLOCK`, with IDs and codes only. `reason_code` holds every reason, separated by commas. `REPUBLISHED` is added when the saved decision was published on a later attempt. The first attempt may not have reached Kafka.

- A decision and its row are saved together, so neither exists without the other.
- The `REPUBLISHED` row is written after publishing. If it cannot be written, the event is tried again.
- An event that is set aside adds `REFUSED` with the action `READ_EVENT` and the reason. `event_position` holds its place, for example `transfer.requested/3/17`, and is unique.
- A person who may not read the comparison adds `REFUSED` with the action `READ_COMPARISON`, their own ID and `WRONG_ROLE` or `CONFLICTING_ROLES`.
- A summary adds `WRITTEN` with the action `WRITE_SUMMARY`, the ID of the service that asked and the correlation ID of the payment. A refused request for one adds `REFUSED`, like a refused comparison. Reading a saved summary again adds nothing.
- An event that is still being retried is only in the technical log, because nothing has been done yet.
- Triggers refuse changes. They stop mistakes, not an attacker with the service's password: `fraud_user` owns the table, so it could remove the triggers.

## Settings

All are required, except `DB_PORT`, which is 5432 without a value, and `OPENAI_API_KEY`. Without that key the AI is off.

`FRAUD_MODE`, `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, `JWT_ISSUER`, `JWT_KEYS_URL`, `OPENAI_API_KEY`

`JWT_ISSUER` is the name inside every token and is only compared. `JWT_KEYS_URL` is where the public keys are fetched. ADR 0006 explains why these are two addresses.

## Folders

The same as in the Java services. Start reading at `app/service/impl/score_transfer_service_impl.py`.

| Folder | Holds |
|---|---|
| `controller/`, `dto/`, `exception/` | `/health`, `/api/fraud/comparison` and `/api/fraud/summaries`, the JSON, and the error answers |
| `client/` | Fetching Keycloak's keys, checking tokens with them, and the call to the AI |
| `service/` | Interfaces, written as `typing.Protocol`, with the implementation in `impl/` |
| `domain/`, `enums/` | The old rule, the new rules, the words of the summary, the question to the AI and the checks on its answer, money and transfers, in plain Python |
| `repository/` | PostgreSQL, and the SQL files in `migrations/` |
| `messaging/` | The Kafka consumer and publisher |
| `config/` | Settings, logging and the daily job. `main.py` wires everything together |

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
