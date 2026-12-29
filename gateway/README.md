# Gateway

The front door to the wallet, the case service and the fraud service. It checks the token, passes five calls on to the wallet, five to the case service and one to the fraud service, and closes everything else. Two of them run behind the load balancer. It has no database and no business rules.

> **Publish no port for this service.** There is no HTTPS, and health is open to anyone who can reach it. Only the load balancer has a port.

## What is open

| Call | Token | Goes to |
|---|---|---|
| `POST /api/transfers` | needed | wallet |
| `GET /api/transfers` | needed | wallet |
| `GET /api/transfers/{id}` | needed | wallet |
| `GET /api/accounts` | needed | wallet |
| `GET /api/accounts/{id}` | needed | wallet |
| `GET /api/cases?status=OPEN` | needed | case service |
| `GET /api/cases/{id}` | needed | case service |
| `POST /api/cases/{id}/resolve` | needed | case service |
| `GET /api/set-aside-events` | needed | case service |
| `POST /api/set-aside-events/{id}/replay` | needed | case service |
| `GET /api/fraud/comparison` | needed | fraud service |
| `GET /actuator/health` | not needed | nowhere, the gateway answers |

- Any other address or method gets `401` without a token and `404` with one. The health and API documentation of the services are therefore not reachable from outside.
- An address with tricks such as `..`, `//`, `;` or `%2f` gets `400`, with or without a token. An open address with an encoded letter, such as `%61`, counts as closed.
- To open a new call, add it in both `GatewayRoutes` and `SecurityConfiguration`. If one is forgotten, the call stays closed.

## A payment or a decision is never sent twice

If a connection breaks after a `POST` was sent, nobody knows whether the wallet has booked it. Sending it again could be a second payment. So the gateway never sends a `POST` again, and tells the customer to try again with the same `Idempotency-Key`. The wallet then answers with the first payment.

The same holds for an analyst's decision. It needs no key: the case service recognises the same decision with the same note, and counts it once. The error texts for cases say so, and do not mention payments. Those for the comparison and the list of set-aside events only say to try again, because reading changes nothing.

An analyst can also ask to send a set-aside event again. The gateway does not repeat that `POST` either. The error text says that a second click is safe and does nothing more, because the case service counts only the first.

| What happened | Answer | Has the service seen it? |
|---|---|---|
| The service answered, also with an error | That answer, unchanged | Yes |
| No connection within 1 second | `503` | No |
| The connection broke, or the answer stopped halfway | `502` | Unknown |
| No answer within 10 seconds | `504` | Unknown |

- **The client is Java's `HttpClient`, chosen by hand.** Java's older one, `HttpURLConnection`, can send a `POST` again by itself when a kept connection turns out to be closed.
- `HttpClient` does send a `GET` again, once, when the connection ends before the first byte of an answer. That cannot be switched off. Reading twice moves no money, but the wallet and the fraud service record every refused read, and the case service every read of a case. So one refused `GET`, or one read of a case, can be in the audit log twice. For a `POST` it needs the setting `jdk.httpclient.enableAllMethodRetry`, which the gateway fixes to `false`.
- HTTP/1.1 only, because over HTTP/2 the client can repeat a `POST` that the other side says it did not process.
- Idle connections to the services are closed after 10 seconds. The wallet closes them after 20, and a payment sent at exactly that moment would end in a `502`. The fraud service may close them earlier. That is harmless, because it only gets a `GET`, which is sent again.
- If a large answer breaks off after the status was already sent, the gateway cuts the connection, so half an answer never looks complete.

## One service down does not stop the others in the gateway

Each call has its own time limit, and each service its own connections. A call that waits for a hanging service also holds a thread. Tomcat has 200 by default, so one hanging service could use them all and block the others too. The gateway therefore uses Java's virtual threads, which are cheap enough to have one for each waiting call.

**The limit is in NGINX, in front of both gateways.** It has 512 connections, and each waiting request uses two. So about 250 requests waiting for one hanging service fill it, and then the other services and the login cannot be reached either, until the waiting ones end after at most 10 seconds.

## Login

The checks are the same as in the wallet and are copied, because services share only `contracts/`: signed by Keycloak with RS256, not expired, right issuer, audience `safesend-api` and a user ID. Otherwise the answer is `401`. While Keycloak's keys cannot be fetched it is `503`. The service behind it checks everything again.

**The gateway does not check roles.** The services refuse a wrong role with `403` and record it in their audit logs. If the gateway refused it first, that entry would be missing.

## What the services get to see

- The address without its query, the body, and the headers `Authorization`, `Idempotency-Key`, `API-Version`, `Content-Type` and `Accept`, all unchanged. The case service does not get `Idempotency-Key`. The fraud service gets neither that nor `Content-Type`, and never a body. Every other header is dropped, so a caller cannot fake an address or a user with one.
- **Only the list of cases gets a parameter:** `status=OPEN`, written by the gateway and never copied from the caller. If the status is missing, unknown, repeated, or anything in the query is encoded with `%`, the gateway leaves it out and the case service answers `400`. The gateway does not refuse it itself, because the case service checks the role first and must record a customer who tries this.
- The gateway reads the whole body first, at most 16 KB. A larger one gets `413`. Half a request never reaches a service. A body sent with the comparison is ignored.

Every answer has the header `X-Served-By` with the name of the gateway, so you can see the load balancing.

## Log

The gateway keeps no audit log. Every business action happens in the services, which each keep their own, and the gateway has no database to save entries in. A `401` is only in the technical log, as in the services, because without a valid token there is no known user to name.

The log holds the status and the type of an error. It never holds a token, a body, a query, a note, or an account or case ID.

## Settings

| Setting | Value |
|---|---|
| `WALLET_URL` | Scheme, host and port of the wallet, such as `http://wallet:8080` |
| `CASES_URL` | The same for the case service, such as `http://cases:8080` |
| `FRAUD_URL` | The same for the fraud service, such as `http://fraud:8000` |
| `INSTANCE_NAME` | `gateway-1` or `gateway-2` |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI` | The name of Keycloak inside the token. The gateway only compares it |
| `SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI` | Where the gateway fetches the public keys, inside the Docker network |

Without any one of them the gateway does not start. It does start without Keycloak and without the services, so customers can pay while fraud is down.

## Build and test

Needs Java 21. Any other Java version is refused. The tests need no Docker. They take more than five minutes, because some wait for real time limits.

```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./mvnw -B verify
```
