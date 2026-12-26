# Gateway

The front door to the wallet. It checks the token, passes three calls on to the wallet and closes everything else. Two of them run behind the load balancer. It has no database and no business rules.

> **Publish no port for this service.** There is no HTTPS, and health is open to anyone who can reach it. Only the load balancer has a port.

## What is open

| Call | Token | Goes to |
|---|---|---|
| `POST /api/transfers` | needed | wallet |
| `GET /api/transfers/{id}` | needed | wallet |
| `GET /api/accounts/{id}` | needed | wallet |
| `GET /actuator/health` | not needed | nowhere, the gateway answers |

- Any other address or method gets `401` without a token and `404` with one. The wallet's health and API documentation are therefore not reachable from outside.
- An address with tricks such as `..`, `//`, `;` or `%2f` gets `400`, with or without a token. An open address with an encoded letter, such as `%61`, counts as closed.
- To open a new call, add it in both `GatewayRoutes` and `SecurityConfiguration`. If one is forgotten, the call stays closed.

## A payment is never sent twice

If a connection breaks after a `POST` was sent, nobody knows whether the wallet has booked it. Sending it again could be a second payment. So the gateway never sends a `POST` again, and tells the customer to try again with the same `Idempotency-Key`. The wallet then answers with the first payment.

| What happened | Answer | Has the wallet seen it? |
|---|---|---|
| The wallet answered, also with an error | That answer, unchanged | Yes |
| No connection within 1 second | `503` | No |
| The connection broke, or the answer stopped halfway | `502` | Unknown |
| No answer within 10 seconds | `504` | Unknown |

- **The client is Java's `HttpClient`, chosen by hand.** Java's older one, `HttpURLConnection`, can send a `POST` again by itself when a kept connection turns out to be closed.
- `HttpClient` does send a `GET` again, once, when the connection ends before the first byte of an answer. That cannot be switched off. Reading twice moves no money, but the wallet records every refused read, so a refused `GET` can then be in the audit log twice. For a `POST` it needs the setting `jdk.httpclient.enableAllMethodRetry`, which the gateway fixes to `false`.
- HTTP/1.1 only, because over HTTP/2 the client can repeat a `POST` that the other side says it did not process.
- Idle connections to the wallet are closed after 10 seconds. The wallet closes them after 20, and a payment sent at exactly that moment would end in a `502`.
- If a large answer breaks off after the status was already sent, the gateway cuts the connection, so half an answer never looks complete.

## Login

The checks are the same as in the wallet and are copied, because services share only `contracts/`: signed by Keycloak with RS256, not expired, right issuer, audience `safesend-api` and a user ID. Otherwise the answer is `401`. While Keycloak's keys cannot be fetched it is `503`. The wallet checks everything again.

**The gateway does not check roles.** The wallet refuses a wrong role with `403` and records it in its audit log. If the gateway refused it first, that entry would be missing.

## What the wallet gets to see

- The address without its query, the body, and the headers `Authorization`, `Idempotency-Key`, `API-Version`, `Content-Type` and `Accept`, all unchanged. Every other header is dropped, so a caller cannot fake an address or a user with one.
- The gateway reads the whole body first, at most 16 KB. A larger one gets `413`. Half a payment never reaches the wallet.

Every answer has the header `X-Served-By` with the name of the gateway, so you can see the load balancing.

## Log

The gateway keeps no audit log. Every business action happens in the wallet, which records it, and the gateway has no database to save entries in. A `401` is only in the technical log, as in the wallet, because without a valid token there is no known user to name.

The log holds the status and the type of an error. It never holds a token, a body, a query or an account ID.

## Settings

| Setting | Value |
|---|---|
| `WALLET_URL` | Scheme, host and port of the wallet, such as `http://wallet:8080` |
| `INSTANCE_NAME` | `gateway-1` or `gateway-2` |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | The name of Keycloak inside the token. The gateway only compares it |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` | Where the gateway fetches the public keys, inside the Docker network |

Without any one of them the gateway does not start. It does start without Keycloak or the wallet.

## Build and test

Needs Java 21. Any other Java version is refused. The tests need no Docker. They take about two minutes, because some wait for real time limits.

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw -B verify
```
