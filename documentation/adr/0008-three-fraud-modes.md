# 8. Three fraud modes, and a safeguard for large payments

**Status:** accepted, 27 December 2026

**Context:** the old rule sends 5000.00 or more to a person and approves everything else, so fraudsters split a payment into parts just under that. Five new rules look at the sender's history instead. Replacing a rule that holds customers' money is risky, so the new rules must first be watched without deciding anything.

**Decision:** `FRAUD_MODE` chooses, and changing it needs only a restart. The default in the Compose file was `LEGACY` at first, and is now `SHADOW`: see the note at the end.

| Mode | Who decides | What is saved |
|---|---|---|
| `LEGACY` | Old rule | Old result. The history is written, but not read |
| `SHADOW` | Old rule | Both results |
| `LIVE` | New rules and the safeguard | Both results |

A payment that already has a decision keeps it, whatever the mode is now. A repeat publishes the saved event.

**The safeguard:** the new rules look at what is unusual for a sender, so a customer who normally pays 4000.00 could send 9000.00 unnoticed. The owner decided on 27 December 2026 that 5000.00 or more always goes at least to review. In `LIVE`, a payment that the old rule sends to a person and the new rules approve becomes `REVIEW`, with `AMOUNT_AT_OR_OVER_LIMIT` as the last reason. The score stays the same. A `REVIEW` or `BLOCK` of the new rules is not touched.

**What the safeguard changed stays visible:** `new_decision`, `new_score` and `new_reasons` in `decisions` hold what the new rules said themselves. In `LIVE`, `final_decision` differs from `new_decision` only when the safeguard acted. The database refuses any other difference.

**Why SHADOW cannot hurt:** reading the history, running the new rules and saving both results is one attempt of at most 3 seconds, in one transaction. If anything goes wrong, that transaction is dropped, and a second one saves the old decision without needing the new rules. This covers a database error, a slow query, a wait for the lock, a lost connection and a mistake in a rule. The row then says `new_failed`, and the log names only the kind of error. A savepoint would be shorter, but it does not survive a lost connection. In `LIVE` there is no other decision, so a failure is tried again like any other.

**One payment per sender at a time:** two services could both read the history before either has saved, and both would miss the sixth payment in 10 minutes. So reading the history, deciding and saving are one transaction, which first takes a PostgreSQL lock for that sender. The lock comes before the reading, and the isolation level is `READ COMMITTED`: each statement then sees what was committed before it started, including the payment of the service that held the lock before. A stricter level would keep an older view. Other senders do not wait.

**What counts as history:**

- **A past payment** is one whose final fraud decision was `APPROVE`, whoever decided. This is used for the number of past payments, the average and the known recipient. Otherwise a blocked payment would make its own recipient look familiar.
- **Every attempt** counts for the 10 minutes and the 24 hours, including the current one. A payment exactly 10 minutes old no longer counts.
- **Time comes from the event**, not from the clock. Payments that waited during an outage would otherwise look like a fast series. A saved payment dated up to 5 minutes later still counts, because the clocks of two wallets can differ. One dated later than that does not, or a single wrong date far in the future would count in every window until then.

**The audit log** keeps all reasons of a decision in `reason_code`, separated by commas. The table is insert-only, so its rows should not be converted, and an old row with one code already has this form.

**The limits:**

- An analyst's approval does not count as a past payment yet, because fraud does not hear about it. A recipient whose payments are always reviewed stays new.
- In `SHADOW` the old rule still approves payments that the new rules would stop, and those change the sender's average. So the results of `SHADOW` and `LIVE` can differ for the same payments.
- In `SHADOW` slow new rules delay every payment of that service instance, not only those in the same partition, because it handles one payment at a time. If each attempt uses its full 3 seconds, that leaves about 20 payments a minute. The outcomes stay the same, but the others wait longer. Going back to `LEGACY` ends it.
- `LEGACY`, and `SHADOW` after a failure, save without the sender lock. While services in different modes run side by side, a service in `LIVE` can miss a payment that is being saved at that moment.
- Each payment reads all earlier payments of its sender. An index finds them, but a sender with a very long history costs more.

**Rejected:** keeping the old limit as a sixth rule with points, because no number of points means "always at least review" without also changing other scores. Running the new rules after publishing in `SHADOW`, because the comparison could then lose payments when the service stops in between.

**Note, 27 December 2026:** the default in the Compose file is now `SHADOW`. The old rule still decides, so no payment ends differently, but every payment now shows what the new rules would have done. The price is the limit above: slow new rules can delay payments. A `FRAUD_MODE` that somebody has set stays as it is, and an empty one is still refused.
