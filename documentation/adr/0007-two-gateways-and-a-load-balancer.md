# 7. Two gateways behind a load balancer, and a POST is never sent again

**Status:** accepted, 27 December 2026

**Context:** customers must reach SafeSend from their own computer, and one gateway must be able to die without stopping it. Every extra step between customer and wallet is also a place where a payment could be sent twice.

**Decision:** two layers. NGINX has the only published port, `127.0.0.1:8080`. It shares requests between two gateways and passes login pages to Keycloak. The gateways know the routes, check the token and pass it on. The wallet still checks everything again.

**A POST is never sent again:** when a connection breaks halfway, nobody can tell whether the wallet got the payment. NGINX therefore passes a `POST` to the other gateway only if nothing had been sent yet. Its setting `non_idempotent` would remove that rule and must never be added. The gateway never sends a `POST` again either. The customer gets `502` or `504` and tries again with the same `Idempotency-Key`, and the wallet then answers with the first payment. An analyst's decision needs no key: sending the same one again is safe, see ADR 0009.

**A GET may be sent again:** NGINX may pass it to the other gateway, and Java's HTTP client in the gateway may send it to the service once more if the connection ends before an answer. Reading moves no money. But the wallet, the case service and the fraud service record every refused read, and the case service also every allowed read of a case. So one refused `GET` can be in the audit log more than once, and the log can show an analyst reading a case twice who opened it once.

**Time limits get shorter towards the inside:** NGINX waits 15 seconds and the gateway 10. The inner one gives up first and can say what went wrong. Idle connections work the same way: NGINX closes them after 10 seconds and the gateway keeps them at least 30, so NGINX does not send a `POST` on a connection that is just closing.

**Networks:**

| Network | Who is on it |
|---|---|
| `front` | NGINX, both gateways, Keycloak |
| `services` | Both gateways, wallet, case service, fraud |
| `data` | PostgreSQL, Kafka, wallet, case service, fraud, Keycloak |

A container reaches only those it shares a network with. So the gateways cannot reach Kafka, which has no login, or the databases, and NGINX cannot reach the wallet, the case service or fraud. Fraud can reach the wallet and the case service, and only their token checks refuse it. **Changed on 27 December 2026:** fraud joined `services`. Before, it was only on `data`, and the gateways could not reach it. Now they fetch the comparison of the old and new rules from it, for analysts. Fraud stays on `data`, for Kafka and its database. The gateways open only `GET /api/fraud/comparison`, and do not wait for fraud when they start: a payment must be accepted while fraud is down.

`infra/check_platform.sh` compares the Compose file with this table. `services` and `data` have no route to the internet. `front` has one, because Docker cannot publish a port without it.

**The admin console is closed on the published port**, as ADR 0006 requires. Admin work is done inside the Keycloak container, see `infra/keycloak/README.md`.

**The web app** is served by NGINX as well. Its pages, the API and the login then share one address, so the browser needs no exceptions for calls between addresses. The finished files are part of the NGINX image, and nobody needs Node to run SafeSend. Only the known pages and files are served, with the browser rules from ADR 0012.

**Rate limits:** one for `/api/` and a stricter one for login. They slow down password guessing and floods of fake tokens.

**The limits:**

- The networks separate containers from each other, not from this computer. On Linux a program here can normally open a container's own address directly, past NGINX, its rate limits and the closed admin console. The `master` realm has no lockout, so such a program can try the administrator's password as often as it likes. Other computers cannot use the published port.
- Docker gives NGINX the same address for every caller from this computer. So everyone shares one rate limit, and one busy caller can use it up for all. That is fine for a local demo. A real deployment needs the caller's own address.
- While a gateway is gone, NGINX keeps its old address if Docker's DNS answers with an error instead of "not found". If Keycloak restarts in that time and gets this address, some `/api/` requests get Keycloak's `404` until the gateway is back. No payment is made by that.
- Keycloak believes the forwarding headers of every container that reaches it. A container could fake its address in Keycloak's log, but not the token issuer, which is fixed.
- NGINX has 512 connections in total, and each waiting request uses two: one to the caller and one to a gateway. So about 250 requests that wait for one hanging service fill it. Until they end, after at most 10 seconds each, NGINX takes no new ones, also not for the other services or for login.
- There is no HTTPS, so the port must stay on `127.0.0.1`.
- NGINX, Keycloak, PostgreSQL, Kafka, the wallet, the case service and the fraud service each run once. If one stops, so does its part.

**Rejected:** publishing both gateways, which leaves the choice and the retry to every caller. Moving to the other gateway on `502`, `503` or `504`, because a gateway that answers has already handled the request. One network for everything, where a broken gateway could send events to Kafka.
