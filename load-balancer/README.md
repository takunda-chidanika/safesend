# Load balancer

NGINX is the only part of SafeSend with a published port: `127.0.0.1:8080`, which other computers cannot use. On Linux, programs on your own computer can also open the containers directly, see the limits in ADR 0007. NGINX shares `/api/` between two gateways and passes the login pages to Keycloak. The reasons are in [ADR 0007](../documentation/adr/0007-two-gateways-and-a-load-balancer.md).

## What is open

| Address | Goes to |
|---|---|
| `/api/` | `gateway-1` or `gateway-2` |
| `/auth/realms/safesend/protocol/openid-connect/`, `/auth/realms/safesend/login-actions/` and `/auth/realms/safesend/.well-known/openid-configuration` | Keycloak |
| `/auth/resources/` | Keycloak, for the styles and scripts of the login page |

Through this port, everything else answers `404`, including the admin console, Keycloak's `master` realm and its account pages. So does any path with `%`, `;`, `//`, `.` or `..` as a part, because NGINX and the server behind it could read it differently.

Only the name `localhost` works. Any other name, also `127.0.0.1`, gets `421`. Otherwise a website could point its own name at your computer and use this port from your browser.

## When a gateway fails

| What happens | `GET` | `POST` |
|---|---|---|
| No connection within 1 second | Other gateway | Other gateway, because nothing was sent |
| The connection breaks after sending, or no answer in 15 seconds | Other gateway | `502` or `504`, and never sent again |
| The gateway answers `502`, `503` or `504` | Goes to the caller | Goes to the caller |

After a `502` or `504` for a payment, the result is unknown. Send it again **with the same `Idempotency-Key`**. After one for an analyst's decision the result is unknown too, and the same decision with the same note can safely be sent again.

A gateway that failed is left out for 5 seconds. One that comes back with another address is found through Docker's DNS.

## Limits

- **Rate:** 50 requests a second for `/api/` with room for 200 at once, and 2 a second for login with room for 20. Above that the answer is `429` with `Retry-After`. The files of the login page have no limit.
- **Size:** 16 KB for a request body.
- **Logs:** the time, address, method, path, status and gateway. A path of an unknown form is shown as `(other)`. NGINX's error messages about requests are switched off, because they contain the full address, and login addresses hold codes.

## Change and test it

The configuration is mounted into the official image. There is nothing to build, and the test uses exactly the same file. NGINX reads it only when it starts:

```bash
docker compose up -d --force-recreate --wait load-balancer
bash load-balancer/test.sh
```

The test needs only Docker and takes about three and a half minutes. It runs next to a running SafeSend, against small fake gateways in `stub.py` that count requests. At the end it adds the forbidden setting `non_idempotent` to a copy, to show that it would notice a second `POST`.
