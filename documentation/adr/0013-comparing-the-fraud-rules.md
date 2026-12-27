# 13. Show analysts where the old and the new fraud rules differ

**Status:** accepted, 27 December 2026

**Context:** in `SHADOW` and `LIVE` the fraud service saves what both sets of rules say about each payment (ADR 0008), but nobody can see it. Someone must see it before the new rules may decide. Until now the fraud service only read Kafka, so it had no login.

**Decision:** `GET /api/fraud/comparison` shows how often both agree, and the newest 100 payments where they differ. Only an analyst who is not also a customer may read it. The fraud service checks the token itself, as the wallet and the case service do (ADR 0006).

**The new rules' own decision is compared**, before the safeguard for 5000.00 or more. The safeguard makes the result look like the old one exactly where the new rules are weaker, so it would hide what matters most. What really happened is shown next to it.

**One snapshot:** the numbers and the list are read in one read-only `REPEATABLE READ` transaction. By default each statement sees what is saved at its own start, so a payment saved between the two would be in the list but not in the numbers.

**Scoring never waits for a comparison or for Keycloak.** Payments and web calls share one process and one event loop, so three things are kept apart:

- The comparison and the audit entries of refused calls have two database connections of their own. Scoring has two others.
- A comparison gives up after 3 seconds, or 5 if PostgreSQL stops answering. The gateway waits for 10.
- One separate thread fetches Keycloak's keys. Calls wait at most 2 seconds for it, all for the same answer.

**The login check** uses PyJWT with the library cryptography. The algorithm is fixed to `RS256` and never taken from the token, because its sender could otherwise choose a weaker one. PyJWT's own store of keys is not used: it blocks while it waits, and does not use known keys while Keycloak is down. Ours keeps them for up to 55 minutes, like the Java services.

**An unknown key name** makes the service ask Keycloak again, but at most once every 5 seconds. The Java services have no such limit, because theirs would block a new key for 30 seconds. Here a new key is refused for 5 seconds at most, and invented names cannot cause a flood of questions.

**Reading is not recorded, so the answer names nobody.** It has no account, payment or user ID. An entry for every "Refresh" would fill the audit log and say little. A refused attempt is recorded before the `403` is sent. If that fails, the caller gets `503` instead.

**The limits:**

- An amount together with an exact time can still point to a payment, for someone who can also see the payments.
- Each comparison counts all payments, so it gets slower as they add up. With very many it would always answer `503`.
- Scoring and comparing still share one PostgreSQL and one processor.
- A role that is taken away works until the token expires, up to about 6 minutes (ADR 0006).
- When the service stops, a call that is still running after 1 second is cut off. Otherwise stopping could take longer than the 10 seconds that Docker allows.

**Rejected:** letting the case service or the gateway check the login for fraud, because anything else on the network could then read the comparison. Asking Keycloak about each token, which makes every call depend on it. Reading through the connections of scoring, because two slow comparisons would stop all payments.
