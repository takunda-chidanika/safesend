# SafeSend

A payments demo that checks every transfer for fraud before the money moves. The bank, customers and money are fictional.

![System design](documentation/system-design.png)

| Part | Planned stack |
|---|---|
| Wallet service | Java 25, Spring Boot |
| API gateway | Java 21, Spring Cloud Gateway |
| Case service | Java 17, Spring Boot |
| Fraud service | Python, FastAPI |
| Web app | Angular |
| Platform | Kafka, PostgreSQL, Keycloak, NGINX, Docker Compose |

The Java versions differ on purpose, to show that each service can upgrade on its own. See `documentation/adr/0002-java-version-per-service.md`.

## Start it

You need Docker with Compose. The containers may use up to about 4.3 GB of memory together. First copy `.env.example` to `.env` and replace every value with your own password. Its comments say which characters need care. Then:

```bash
docker compose up -d --build --wait
docker compose exec -T postgres psql -U wallet_user -d wallet_db < infra/seed/wallet.sql
```

The second command adds two demo customers with 10000.00 each. It is safe to run twice.

To change which fraud rules decide, set `FRAUD_MODE` in `.env` to `LEGACY`, `SHADOW` or `LIVE`, as `.env.example` explains, and run the first command again. `docker compose exec fraud printenv FRAUD_MODE` shows the mode that is running.

## What is open

One published port, `http://localhost:8080`, for your own computer only:

| Address | What it is |
|---|---|
| `/api/transfers`, `/api/transfers/{id}` and `/api/accounts/{id}` | The API. Every call needs a customer's token |
| `/auth/realms/safesend/...` and `/auth/resources/` | Login, only the addresses it needs |

Everything else on this port answers `404`, also `/` until the web app exists. The Keycloak admin console is closed there on purpose, see `infra/keycloak/README.md`. On Linux, a program on your own computer can still open the containers directly, past the load balancer. ADR 0007 explains this limit. Use `localhost` and not `127.0.0.1`, which is refused.

## Pay 100.00 with curl

This asks for the password of `customer1`, which you set as `DEMO_CUSTOMER_PASSWORD`. The password and the token travel over standard input, so they are not in your shell history or in the list of running programs. Run it in Bash:

```bash
read -rsp 'Password of customer1: ' PASSWORD; echo
TOKEN=$(printf '%s' "$PASSWORD" | curl -s http://localhost:8080/auth/realms/safesend/protocol/openid-connect/token \
  -d grant_type=password -d client_id=safesend-test -d username=customer1 --data-urlencode password@- \
  | sed -nE 's/.*"access_token":"([^"]+)".*/\1/p')
unset PASSWORD
```

Choose a key for this payment. A new key means a new payment:

```bash
KEY="payment-$(date +%s)"
```

Send it:

```bash
printf 'Authorization: Bearer %s' "$TOKEN" | curl -i http://localhost:8080/api/transfers \
  -H @- -H 'Content-Type: application/json' -H "Idempotency-Key: $KEY" \
  -d '{"senderAccountId":"11111111-1111-4111-8111-111111111111","recipientAccountNumber":"1000000002","amount":"100.00","currency":"ZAR"}'
```

The answer is `202`, and `X-Served-By` names the gateway. The token lasts 5 minutes. After a `502`, a `504` or no answer, repeat **only the last command**. It uses the same `KEY`, so the payment is not made twice. If the token has expired, get a new one first, but keep the `KEY`.

`bash infra/demo/smoke.sh` checks the whole route on a fresh database, and `bash infra/check_platform.sh` checks the platform.

## Single points of failure

There are two gateways, so one can stop without stopping SafeSend. These run only once:

| Part | If it stops |
|---|---|
| NGINX | Nothing answers on the published port |
| Keycloak | Nobody can log in. Tokens already issued work until they expire, while the gateways and the wallet still have the keys |
| PostgreSQL | No payments, no balances and no logins |
| Kafka | Payments are accepted, but wait for their fraud check |
| Wallet | No payments and no balances. A second one is planned |

## More

- Detailed diagrams: `documentation/c4/`
- What it is: `SAFESEND_PROJECT_BRIEF.md`
- Set it up: `SETUP.md`
- Policies: `policies/`
- Terms and privacy: `legal/`
- Licence: MIT, see `LICENSE`
