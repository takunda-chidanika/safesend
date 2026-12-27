# 11. US dollars, and only one currency

**Status:** accepted, 27 December 2026

**Context:** SafeSend knows exactly one currency. It was the rand (`ZAR`), fixed in the code of three services, in the event contracts and in one database rule. The owner decided to use US dollars instead.

**Decision:** `USD` replaces `ZAR` everywhere, and every number stays the same: 100.00 stays 100.00, and payments of 5000.00 or more still go to review. Nothing is converted. A payment request in any other currency gets `400`, and an event in any other currency is set aside as `UNREADABLE_EVENT` (ADR 0010). The case service checks only events that need a case, and ignores the others.

**The demo data must be reset once**, with `docker compose down -v`. This deletes all of it and cannot be undone. It is needed because:

- The wallet and fraud have no column for the currency of an amount, so old rand amounts would silently count as dollars.
- Events in `ZAR` that still wait in Kafka or in an outbox would be refused and set aside. Fraud also saves each decision as a finished event, and would publish an old one in `ZAR` again.

Only the case service stores the currency of a payment. Its migration stops with a clear message if it finds a case in `ZAR`. This notices a forgotten reset only if there is such a case. Without one, nothing warns about the old balances.

**To undo this change**, revert the pull request and reset the demo data again. Without that second reset, dollar balances would silently count as rand, and the old case service could not open any case, because the database would still allow only `USD`.

**Two exceptions to our own rules**, accepted by the owner on 27 December 2026, for this change only:

1. **One pull request changes three services.** The rules ask for one service at a time. But each service accepts exactly one currency, so services from before and after the change refuse each other's events. In between, no payment could finish.
2. **The contracts stay version 1.** `contracts/README.md` asks for a new version when a currency is added, because a consumer that does not know it would fail. A version 2 lets old and new services run side by side. Here none do: all three change together, nobody outside reads these events, and the reset removes the old ones. The rule stays for every later change.

**A second currency would need more than another allowed value:**

- a currency saved with every account, transfer, ledger entry and past payment in fraud's history
- a rule for payments between accounts in different currencies: refuse them, or exchange with a rate that is saved with the payment
- fraud limits and averages for each currency, because 5000.00 is not worth the same in both
- amounts without exactly two decimals, if the currency has none or three
- version 2 of all three events, which every consumer supports before a producer sends it

**Rejected:** converting the old amounts, because demo data is not worth a rate and a migration in three databases. Accepting both currencies for a while, because the wallet could not tell which one a balance is in.
