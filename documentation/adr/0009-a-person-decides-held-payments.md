# 9. A person decides about a held payment, once

**Status:** accepted, 27 December 2026

**Context:** fraud sends some payments to a person, and their money stays reserved until that person decides. The decision moves a customer's money, and the person sees someone else's payment. So it must count exactly once, and it must be clear afterwards who saw and decided what.

**Decision:** the case service opens one case for each held payment. An analyst reads it, then approves or rejects it with a note. The decision, the note, the audit entry and the event `case.resolved` are saved in one transaction, and the event leaves through an outbox. The wallet then moves or releases the money.

**A decision is final**, because the money may already have moved. The case is locked while someone decides, so of two analysts the first one counts and the second gets `409`. The same analyst sending the same decision and note again gets the same answer and no second event. So after a timeout, sending it again is safe without an `Idempotency-Key`. Undoing a decision would need a new payment in the other direction.

**`200` means decided, not paid.** The event reaches the wallet a moment later, or when Kafka or the wallet is back. Waiting for the wallet would make every decision depend on both. The analyst does not see whether the money has moved, but the customer's payment shows it.

**One event per payment, so the order does not matter:** ADR 0003 keeps the events of one sender in order with the lock on the sender's account. The case service has no such lock, so two decisions about one sender can leave in the other order. This does no harm. Each payment has one case and each case one decision, so two events are always about two different payments, and the wallet handles each by itself.

**Nobody is both customer and analyst:** the case service refuses anyone whose token has both roles, so nobody approves their own payment.

**Reading is recorded:** opening a case shows someone else's payment, so the audit entry is saved before the case is shown. The list is not recorded, and therefore names no account and no transfer.

**Notes stay in one place:** a note is free text about a customer. It is only in the table `case_notes` and in the answer for that case, never in a log, an event, the list or the audit log. An account number has 10 digits, so a note with a number of 10 digits is refused, also when it is written in groups. Notes are kept until the demo data is reset with `docker compose down -v`. `policies/data-protection.md` has no limit for them yet.

**The limits:**

- A person with two separate logins can still approve their own payment. So can a customer who becomes an analyst while their payment is held. The case service knows account IDs, but not who owns them.
- The rule for notes stops mistakes. It does not stop someone who hides a number, for example with dots or words.
- **Payments held before the case service first started** get a case only if Kafka still has their event. It deletes events after 7 days, so an older payment gets none and its money stays reserved. `case-service/README.md` has a command that finds such payments. Nothing repairs them yet.
- **Kafka has no login**, so any container on the `data` network could send a false `case.resolved`: PostgreSQL, Keycloak, fraud, the wallet or the case service. It could complete or reject a payment that is waiting. The wallet compares the accounts and the amount with the payment, so a false event cannot invent a payment or change where the money goes. The wallet's audit log would then name an analyst who never decided. The sign is an `APPLY_ANALYST_DECISION` in `wallet_db` without a `RESOLVE_CASE` in `case_db` that has the same correlation ID. Nothing looks for this automatically.
- Fraud also shares the `data` network with the case service. No network keeps it away, only the check of the token.

**Rejected:** letting the case service call the wallet, which loses the decision or repeats it when a connection breaks. Letting analysts change a decision, because money that has moved cannot be held again. Recording the list as well, which would add an entry each time a screen refreshes.
