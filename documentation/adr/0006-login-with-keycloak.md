# 6. Log in with Keycloak, and let the wallet check every token

**Status:** accepted, 27 December 2026

**Context:** anyone who could reach the wallet could spend from any account. The wallet must know who is calling, and we do not write our own login or password code.

**Decision:** Keycloak checks the password and issues a signed access token that lasts 5 minutes. The wallet checks each token itself: signature, issuer, expiry, audience `safesend-api` and role. It takes the user from the `sub` claim, never from a header or body. So it stays safe even if the gateway in front of it is wrong.

**One issuer, two addresses:** the browser will reach Keycloak at `http://localhost:8080/auth`, containers at `http://keycloak:8080/auth`. Without a fixed name the issuer would depend on the caller, and the wallet would refuse good tokens. Every token therefore names the browser's address. The wallet compares that name, but fetches the public keys from the internal address.

**When Keycloak is down:** nobody can log in, but the wallet needs only the public keys to check a token. It goes on with keys it fetched earlier. Without keys it answers `503`, and never lets a request through. That is why it does not wait for Keycloak when it starts.

**Someone else's account answers `404`**, the same as an account that does not exist. A `403` would confirm that it is real.

**What the realm file sets:**

- `safesend-web` is for the browser. It cannot keep a secret, so it must use PKCE: a stolen login code is useless without a value that only that browser has.
- `safesend-test` accepts a password directly, for the smoke test. It is for local use and CI only. Keycloak's own `admin-cli` client also does this by default, so the file switches that off in this realm.
- Both clients add the audience themselves, because Keycloak does not. Tokens carry the user ID and roles, but no name or email address.
- The file does not list client scopes. If it did, Keycloak would not create its built-in ones, and tokens could lose `sub` and the roles.
- A refresh token, which gets the browser a new access token, works once. If an old one is used again, Keycloak refuses it and that browser must log in again.
- Ten wrong passwords in a row lock a user for one minute. Further wrong ones make that longer, up to five minutes, never for good.

**Cost:** one more container, with a limit of 1 GB. A token keeps working for up to about 6 minutes after a user is blocked: its 5 minutes, plus one because the wallet allows for clocks that differ by a minute. Keycloak imports the realm file only once, so a change needs the command in `infra/keycloak/README.md`.

**The limits:**

- Keycloak runs in development mode over HTTP. This is not production security, and `safesend-test` must not exist in a real deployment.
- Keycloak's own `master` realm, where its administrator logs in, keeps its password login and has no lockout. Any container on the Docker network can try the administrator's password as often as it likes, and the administrator can reset every user's password.
- So the load balancer, which comes next, must not route `/auth/admin` or `/auth/realms/master`.
- A caller without a login can make the wallet ask Keycloak for its keys, once for each key name they invent. The wallet does not limit this, because fake tokens could then use up the limit and block a real new key. A flood could keep the wallet's request threads busy, so the load balancer must limit request rates before a port is published.

**Rejected:** checking the token only in the gateway, which leaves the wallet open to anything else on the network. Asking Keycloak about every token, which makes each payment depend on it. Our own login code.
