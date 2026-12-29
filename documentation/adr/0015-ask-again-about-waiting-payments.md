# 15. Ask again about payments that wait too long

**Status:** accepted, 29 December 2026

**Context:** a payment waits for two events: `transfer.requested` to fraud and `transfer.scored` back. Kafka deletes events after 7 days, and those that were set aside after 30. If one is lost for good, nothing starts the payment again, and the customer's money stays reserved forever.

**Decision:** the wallet looks once a minute for payments that wait too long, and sends their original `transfer.requested` again, with the same `eventId` and the same text.

| Status | The first time | Every later time |
|---|---|---|
| `PENDING` | 1 hour after the last sending | After another 24 hours |
| `IN_REVIEW` | 24 hours after the last sending | After another 24 hours |

**How:** the event is still in the `outbox` table. The job empties its `sent_at`, and the relay of ADR 0003 sends it like a new one. This change and its audit entry `RESEND_TRANSFER` are saved in one transaction, so neither exists without the other.

**Why one event repairs so much:** fraud saves each decision and publishes the same one again when it is asked again (ADR 0005). So asking again replaces a lost question and also a lost answer. A held payment without a case gets its case too, because the case service reads the same answer.

**A lost decision of an analyst** comes back in the same way. Fraud's repeated answer also reaches the case service. If the case was decided and its `case.resolved` left more than an hour ago, that event did not arrive, so the case service empties its `sent_at` and its own relay sends it again, with the same `eventId`. The hour keeps a decision that is still on its way from being sent twice, and one that still waits in the outbox is never touched. The change and the audit entry `RESEND_DECISION` are saved in one transaction.

**Why no money moves twice:** a repeat has the same `eventId`, and the wallet has saved the IDs of the events that it applied (ADR 0004). Even a new decision with a new ID changes nothing once the payment is `IN_REVIEW` or finished, because fraud decides only about a `PENDING` payment. The case service opens one case for each payment. Each service only adds an audit entry: `REPUBLISHED` in fraud, `REPLAYED` in the others.

**Why not during an outage of Kafka:** an event with an empty `sent_at` still waits in the outbox, so the job never touches it. The time starts only when Kafka has confirmed the event. A payment whose event was sent before the outage can become due during it. The job then marks it once, and the event goes out once when Kafka is back.

**Two wallets at once:** the job locks the rows that it takes and skips those that are locked (`FOR UPDATE SKIP LOCKED`). So a second wallet does not send them again, and the job never waits for a row that somebody else holds. A payment that is being settled at that moment is skipped too. The other way round, a settlement can wait for the job, but only for the moment that its short transaction takes.

**The job has a thread of its own.** Spring runs all timed jobs on one thread by default, and a slow search would then hold up the relay, and with it every new payment. The wallet now has two threads for its two jobs.

**The limits:**

- **An event that is wrong for good comes back every day.** The service that cannot use it sets it aside each time, with a new audit entry. This is on purpose, because the money is still reserved. From the third time on, the wallet's log has a warning with the payment's ID, as long as the payment is `PENDING`.
- **A lost decision of an analyst can take about a day to come back**, because the wallet asks about a held payment only once a day. If it asks less than an hour after the decision left, the repair waits for the next day.
- **A payment that simply waits for a person** is also sent again every day. That does nothing but add audit entries. The log has no warning for `IN_REVIEW`, because the payments that only wait for a person would hide the stuck ones. So a held payment that is really stuck gives no warning either. The command in `case-service/README.md` finds those without a case.
- **During an outage of fraud** of more than an hour, each waiting payment is in Kafka twice. Fraud answers the second one with its saved decision.
- **Resent events go out before new ones**, because the relay takes the oldest first. Usually that is short, because the job marks at most 100 a minute. During a long outage of Kafka it goes on marking, each payment once, so new payments then wait behind more of them.
- **The order is lost** for a payment that fraud never saw. Fraud scores it after newer ones of the same sender.
- **A clean-up job for the outbox**, which does not exist yet, must keep the events of unfinished payments.

**Rejected:** a new event with a new `eventId`, which the services could not recognise as a repeat. Rejecting the payment after some time, because fraud or a person may have approved it already. Asking fraud over HTTP, which would be a second way to the same decision.
