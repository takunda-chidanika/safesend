# Load balancer

NGINX is the only part of SafeSend with a published port: `127.0.0.1:8080`, which other computers cannot use. On Linux, programs on your own computer can also open the containers directly, see the limits in ADR 0007. NGINX serves the web app, shares `/api/` between two gateways and passes the login pages to Keycloak. The reasons are in [ADR 0007](../documentation/adr/0007-two-gateways-and-a-load-balancer.md).

## What is open

| Address | Goes to |
|---|---|
| `/`, `/payments`, `/cases`, `/cases/<id>`, `/comparison`, `/problems`, `/terms`, `/privacy` | The web app. All are the same `index.html` |
| Built files with a hash in their name, `/legal/terms.md`, `/legal/privacy.md`, `/favicon.ico` | The files of the web app |
| `/api/` | `gateway-1` or `gateway-2` |
| `/auth/realms/safesend/protocol/openid-connect/`, `/auth/realms/safesend/login-actions/` and `/auth/realms/safesend/.well-known/openid-configuration` | Keycloak |
| `/auth/resources/` | Keycloak, for the styles and scripts of the login page |

Through this port, everything else answers `404`, including the admin console, Keycloak's `master` realm and its account pages. So does any path with `%`, `;`, `//`, `.` or `..` as a part, because NGINX and the server behind it could read it differently.

The app's addresses accept only `GET` and `HEAD`, anything else gets `405`. A new page of the app needs its address in `nginx.conf`, twice: where it is served and in the list for the log. Source maps are removed from the image, and their names are not served either.

Only the name `localhost` works. Any other name, also `127.0.0.1`, gets `421`. Otherwise a website could point its own name at your computer and use this port from your browser.

## The browser rules of the web app

Every page comes with a Content-Security-Policy: scripts, styles, fonts and calls only from this address, and no other site can show the page in a frame. Even if someone smuggles a script into the page, the browser does not run it.

Angular Material adds styles while it runs. For these, NGINX creates a random code for each answer (`$request_id`). It puts the code in the header and, with `sub_filter`, in `index.html` instead of `CSP_NONCE_PLACEHOLDER`. The browser accepts an added style only with this code. The code must be new each time, so a page is never stored, never answered with "not modified" and never sent from a compressed copy.

Files with a hash in their name are kept for a year, because a changed file gets a new name. The legal texts and the icon are asked for each time.

## When a gateway fails

| What happens | `GET` | `POST` |
|---|---|---|
| No connection within 1 second | Other gateway | Other gateway, because nothing was sent |
| The connection breaks after sending, or no answer in 15 seconds | Other gateway | `502` or `504`, and never sent again |
| The gateway answers `502`, `503` or `504` | Goes to the caller | Goes to the caller |

After a `502` or `504` for a payment, the result is unknown. Send it again **with the same `Idempotency-Key`**. After one for an analyst's decision the result is unknown too, and the same decision with the same note can safely be sent again. The same holds for sending a set-aside event again: a second click does nothing more. In the log, the ID in its address is written as `(id)`.

A gateway that failed is left out for 5 seconds. One that comes back with another address is found through Docker's DNS.

## Limits

- **Rate:** 50 requests a second for `/api/` with room for 200 at once, and 2 a second for login with room for 20. Above that the answer is `429` with `Retry-After`. The files of the login page have no limit.
- **Size:** 16 KB for a request body.
- **Logs:** the time, address, method, path, status and gateway. A path of an unknown form is shown as `(other)`. NGINX's error messages about requests are switched off, because they contain the full address, and login addresses hold codes.

## Change and test it

The image is the official NGINX image plus the finished web app. `Dockerfile` builds the app with Node in a first stage, and nothing of that stage but the finished files gets into the image. So nobody needs Node to run SafeSend, but the first build downloads the libraries. The build context is the root of the repository, because the legal texts come from `legal/`. `.dockerignore` lets in only `web/` and these two texts. After a change in `web/` or `legal/`:

```bash
docker compose up -d --build --wait load-balancer
```

The configuration is not in the image. It is mounted, and the test uses exactly the same file. NGINX reads it only when it starts:

```bash
docker compose up -d --force-recreate --wait load-balancer
bash load-balancer/test.sh
```

The test does not build the app. It uses the NGINX image named in `Dockerfile` with small stand-in files, so it also works in CI. That the real files have names that `nginx.conf` serves is checked by `infra/check_platform.sh`, when the load balancer runs.

No CI job builds this image, and CI does not run `infra/check_platform.sh` or this test for a change only in `web/` or `legal/`. After such a change, build the image and run `bash infra/check_platform.sh` on your own computer.

The test needs only Docker and takes about three and a half minutes. It runs next to a running SafeSend, against small fake gateways in `stub.py` that count requests. At the end it adds the forbidden setting `non_idempotent` to a copy, to show that it would notice a second `POST`.
