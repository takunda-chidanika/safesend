# 5. Save, publish, then commit the offset

**Status:** accepted, 26 December 2026

**Context:** for each `transfer.requested` event, fraud saves a decision in PostgreSQL and publishes `transfer.scored` to Kafka. No transaction covers both. If one of the two is lost, the customer's money stays reserved. If a payment is decided twice, the two decisions could differ.

**Decision:** three steps, always in this order:

1. Save the decision, the history row, the audit entry and the exact text of the event in one database transaction.
2. Publish that text and wait until Kafka confirms it (`acks=all`).
3. Commit the Kafka offset of the incoming event.

**Why no outbox:** the incoming event is the to-do item. If fraud stops before step 3, the offset has not moved, so Kafka delivers the event again. The wallet needs an outbox because its work starts from a web request, which nobody would send again.

**Why it decides once:** `transferId` is the primary key of `decisions`. A repeat finds the saved row and publishes the same text with the same `eventId`, which the wallet ignores if it already has it. The audit log then says `REPUBLISHED`: published on a later attempt, because the first may not have reached Kafka. If two services work on one transfer at the same moment, PostgreSQL lets one save, and the other publishes the saved decision. The same transfer with other details is an error, not a repeat.

**When an event cannot be processed** fraud tries again without end, first after 1 second and later every 30. Only that partition is paused, so other customers continue. The log names the topic, partition and offset, never the content. Since ADR 0010, events that are wrong themselves are set aside after three more tries. During an outage fraud still tries without end.

**When Kafka does not answer:** the library's safe producer and its commit both retry without end, so each has a time limit here. Every 10 seconds the consumer also asks Kafka for its topics, because it would otherwise look idle during an outage. After a failure it reconnects, and `/health` answers `503` until it reads again.

**Cost:** the wallet sometimes receives an event twice. A bad event holds back the later ones in its partition. The 7-day limit of ADR 0004 applies here too, so somebody should act on the error log before Kafka deletes the event. If it is deleted, the wallet sends it again once the payment has waited too long (ADR 0015).

**Rejected:** committing the offset first, which loses decisions. Publishing before saving, which could announce a decision that is then made again differently. Kafka transactions, which do not cover PostgreSQL.
