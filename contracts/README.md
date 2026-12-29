# Event contracts

The only thing the services share. Each file is a self-contained JSON Schema (draft 2020-12), named `<event type>.v<version>.schema.json`, with a valid example in `examples/`.

| Event | Published by | Read by |
|---|---|---|
| `transfer.requested` v1 | wallet | fraud |
| `transfer.scored` v1 | fraud | wallet, cases |
| `case.resolved` v1 | cases | wallet |

## Rules for every event

- **Partition key:** the Kafka message key is `data.senderAccountId`, so one sender's transfers stay in order within a topic. There is no order between topics.
- **IDs** are lowercase UUIDs. The same ID in a different case would be a different key and could land on another partition.
- **`eventId`** is new for each event and stays the same when that event is sent again, so consumers can ignore duplicates. **`correlationId`** is copied from the event that caused this one.
- **`occurredAt`** is when it happened, not when it was published. Always UTC ending in `Z`.
- **`amount`** is a string such as `"3000.00"`: exactly two decimals, greater than zero, at most 13 digits before the point. Never a JSON number, because many parsers turn those into floats.
- **No personal data:** IDs and amounts only. Never names, contact details, full account numbers or tokens.

## Decisions by an analyst

`case.resolved` says that an analyst decided about a held payment: `APPROVE` moves the money, `REJECT` releases it.

- **It can arrive before `transfer.scored`**, because there is no order between topics. The wallet accepts it for a payment that is `PENDING` or `IN_REVIEW`, and never changes a finished one.
- **`resolvedBy` is the analyst's user ID**, the only one in any event. The wallet moves the money, so its audit log must name the person who decided. It is an ID and never a name or an email address.
- **Never in it:** the note, or that one exists, the score and the reasons. The wallet needs none of them, and a note is free text about a customer.

## Scores and reasons

| `decidedBy` | `score` | `reasons` |
|---|---|---|
| `OLD`, under 5000.00 | `null` | `[]` |
| `OLD`, 5000.00 or more, `REVIEW` | `null` | `["AMOUNT_AT_OR_OVER_LIMIT"]` |
| `NEW` | integer, 0 or more | Every rule that fired, even if the result is `APPROVE` |

- The old rule has no score. `null` says so, while 0 would claim that it scored the payment as safe.
- When the new rules would approve a payment of 5000.00 or more, fraud makes it `REVIEW` and adds `AMOUNT_AT_OR_OVER_LIMIT` as the last reason, without changing the score.
- `reasons` is always present. `[]` means no rule fired, so an approval needs no invented "approved" code. `REVIEW` and `BLOCK` need at least one reason.
- The new rule codes are in section 9 of the brief. For `NEW`, the schema checks only their shape, so a new rule does not break old consumers. Show an unknown code as it is, and never fail on it.
- For `OLD`, the schema allows only the reasons in the table. The old rule is fixed, so anything else is a bug.
- The schema does not check that the score fits the decision, because the limits are fraud's own business rule.

## Events that were set aside

An event that a service cannot use goes to that service's own topic: `wallet.dead-letter`, `cases.dead-letter` or `fraud.dead-letter`. Each has 1 partition, keeps events for 30 days and takes up to 2 MB, because the headers make a copy larger than its original. The producer for the copy must allow 2 MB as well. A service writes only to its own. The case service reads all three, shows them to analysts and sends an event back to its original topic when an analyst asks for it. ADR 0010 says when and why.

**Key and value are the original bytes**, unchanged. A missing key or value stays missing. Headers that the original carried are not copied, because our events have none. The copy has exactly these headers, all required and all UTF-8 text:

| Header | Content |
|---|---|
| `safesend-original-topic` | Such as `transfer.scored` |
| `safesend-original-partition` | A decimal number |
| `safesend-original-offset` | A decimal number |
| `safesend-reason` | One of the codes below |
| `safesend-set-aside-at` | UTC, such as `2026-12-27T08:00:00.123Z` |

| Reason | Meaning |
|---|---|
| `UNREADABLE_EVENT` | Not JSON, no value, a wrong type or version, a missing or wrong field, or the same sender and recipient |
| `UNKNOWN_TRANSFER` | The wallet has no such payment or account |
| `DETAILS_DO_NOT_MATCH` | The payment is known, but with other details |
| `EVENT_ID_REUSED` | The `eventId` was already used for another payment |

- **Never in a header:** an error text, a class name or a stack trace, because those can repeat content.
- **The position** of an event is `<topic>/<partition>/<offset>`, such as `transfer.scored/3/17`. `infra/kafka/dead-letters.sh` uses it as the event's name, and so will the audit log of each service.
- **The same event can be there twice.** A replayed event comes back to its original topic with the same `eventId`, without these headers and at a new position.

## Changing an event

The schemas are open: unknown fields are allowed. Services are deployed at different times, so an old consumer must keep working when a producer starts sending a new field.

- **Same version:** add an optional field. Consumers ignore fields they do not know.
- **New version, in a new file:** remove or rename a field, change its type or meaning, make it required, or add a `decision` or `currency` value. Consumers must support the new version before a producer sends it. There is a single exception: the change to `USD` stayed in version 1, see [ADR 0011](../documentation/adr/0011-us-dollars.md).

The cost of open schemas is that a misspelt optional field or a leaked name passes. So **producers test strictly**: their tests also refuse any field that is not in the schema. `infra/check_events.py` shows how.

## Checking from Java and Python

Use any validator that supports draft 2020-12, such as `com.networknt:json-schema-validator` or `jsonschema`. Many ignore `format` by default, so the schemas use patterns as well. A schema cannot check that the sender and recipient differ or that a date is real, so services still must.
