# 4. Apply each fraud decision once, and retry until it works

**Status:** accepted, 26 December 2026

**Context:** fraud's decision moves or releases a customer's money. Kafka delivers an event at least once, so the same decision can arrive twice. The wallet can also stop halfway, or be unable to apply a decision at all.

**Decision:** one database transaction does everything, and Kafka's offset moves on only after its commit:

1. Lock both accounts, always in ID order.
2. Read the transfer. Its accounts and amount must match the event.
3. Save the `eventId` in `processed_events`. If it is already there, change nothing. If the transfer is then still `PENDING`, the ID was used for another payment, and that is an error.
4. If the transfer is no longer `PENDING`, change nothing.
5. Apply the decision, and write the ledger and the audit entry.

**An analyst's decision** (`case.resolved`, added later) follows the same steps, but it also counts for a payment that is `IN_REVIEW`. So in steps 3 and 4, read "`PENDING` or `IN_REVIEW`" for it. Checking only for `PENDING` would skip a reused ID, and the held money would stay reserved without anyone noticing.

**Why it counts once:** if the wallet stops before the commit, nothing happened and Kafka delivers the event again. If it stops after the commit but before the offset moves, the event also comes again, but its ID is already saved.

**Why locks in ID order:** two customers paying each other would otherwise each hold one account and wait for the other. The locks also come before reading the transfer, so its status cannot be out of date.

**When a decision cannot be applied** the wallet tries again without end, first after 1 second and later every 30. This covers a database outage, unreadable JSON, an unknown version, details that do not match and an event ID used for another payment. Spring's default gives up after some attempts, and the customer's money would stay reserved without anyone noticing. Since ADR 0010, events that are wrong themselves are set aside after three more tries. During an outage the wallet still tries without end.

**Cost:** one bad event holds back the later ones in its partition, about a sixth of the senders. Each partition has its own thread, so the others continue. The log names the topic, partition and offset, never the content.

**The limit:** Kafka deletes events after 7 days. A bad event that nobody repairs by then is lost, and so are the decisions waiting behind it that have also expired. Their payments stay `PENDING`. Since ADR 0010 the wallet sets a bad event aside instead, for 30 days. Since ADR 0015 it also asks fraud again about payments that wait too long, which brings back a fraud decision that Kafka has deleted, also after an outage of more than 7 days. A deleted decision of an analyst comes back this way too, because the case service then sends it again.

**Rejected:** remembering handled events only in Kafka's offsets, which move separately from the money. Kafka transactions, which do not cover PostgreSQL. Skipping bad events after a log line, which nobody may read.
