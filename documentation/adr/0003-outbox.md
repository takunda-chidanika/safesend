# 3. Send events through an outbox with one active relay

**Status:** accepted, 26 December 2026

**Context:** accepting a payment changes the database and must also tell Kafka. No transaction covers both. If the wallet stops between the two, the money is reserved but fraud never hears of it, or fraud scores a payment that was rolled back.

**Decision:** save the event in an `outbox` table in the same transaction as the reservation. A relay in the wallet reads the oldest unsent row, sends it, waits until Kafka confirms it (`acks=all`), marks it as sent, then takes the next. If anything fails it stops and tries the same row again.

**One relay at a time:** two wallets run, and two relays could send one customer's payments out of order. The relay needs a PostgreSQL advisory lock, which belongs to the database connection that took it. So the relay has its own connection outside the pool, and reads and marks rows on that same connection. If the connection dies, PostgreSQL frees the lock, the other wallet takes over, and the old relay cannot mark anything.

**Note, 29 December 2026:** the second wallet was left out, so one wallet runs and events wait while it is down. The lock stays, because it also protects against two wallets that overlap.

**During a takeover** the old relay may have sent an event that it can no longer mark. The new one sends it again with the same `eventId`. A repeat is acceptable, because consumers ignore an `eventId` they have seen. A lost event is not, and cannot happen: a row stays unsent until Kafka confirmed it. A late repeat can also arrive after a newer event, which is harmless for the same reason.

**Why the order is safe per sender:** PostgreSQL hands out outbox IDs before commit, so ID 6 can become visible before ID 5. For one sender this cannot happen, because the ID is assigned while the sender's account row is locked, and the lock lasts until commit. Between senders it can, and it does not matter: Kafka keeps order only per sender. ID 5 is not skipped either, because the relay looks for unsent rows and not for IDs above the last one.

**Cost:** events leave up to half a second later and one at a time. An event that Kafka always refuses would block all those behind it. Sent rows stay in the table until a clean-up job exists.

**Rejected:** sending to Kafka inside the transaction, which loses or invents events. Reading the database log with a separate tool, which is one more system to run.
