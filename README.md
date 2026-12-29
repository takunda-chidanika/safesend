# SafeSend

A payments demo that checks every transfer for fraud before the money moves. The bank, customers and money are fictional.

![System design](documentation/system-design.png)

| Part | Built with |
|---|---|
| Wallet service | Java 25, Spring Boot |
| API gateway | Java 21, Spring Cloud Gateway |
| Case service | Java 17, Spring Boot |
| Fraud service | Python, FastAPI |
| Web app | Angular |
| Platform | Kafka, PostgreSQL, Keycloak, NGINX, Docker Compose |

The Java versions differ on purpose, to show that each service can upgrade on its own. See `documentation/adr/0002-java-version-per-service.md`.

The AI that can write the summary of a held payment is built but off, see [Switch the AI on](#switch-the-ai-on). What was not built is under [Left out on purpose](#left-out-on-purpose).

## Start it

You need Docker with Compose. The containers may use up to about 4.9 GB of memory together. First copy `.env.example` to `.env` and replace every value with your own password. Its comments say which characters need care. Then:

```bash
docker compose up -d --build --wait
docker compose exec -T postgres psql -U wallet_user -d wallet_db < infra/seed/wallet.sql
```

The second command adds two demo customers with 10000.00 each. It is safe to run twice.

Then open `http://localhost:8080`.

## Try it in the browser

| Log in as | With the password that you set as | What this person sees |
|---|---|---|
| `customer1`, `customer2` | `DEMO_CUSTOMER_PASSWORD` | Their own balance, a form to send money, and the payments they sent and received |
| `analyst1` | `DEMO_ANALYST_PASSWORD` | The payments that wait for a person, why they are held, and the decision. Also where the old and the new fraud rules differ |

The browser remembers one login at a time. To see several people at once, use a private window or a second browser.

1. Log in as `customer1` and send 6000.00 to account `1000000002`. A payment of 5000.00 or more is held, so it soon says "Being checked by a person", and the money is reserved. `customer2` sees nothing of it yet.
2. Log in as `analyst1`, open the case and approve it with a note. A decision is final.
3. `customer1` sees "Completed" and `customer2` sees the money arrive. If the page says that updates have stopped, press "Refresh".

A smaller payment, such as 100.00, is normally completed by itself in a few seconds. If the answer to a payment gets lost, the page says that it does not know the result. "Try again" is then safe, because it sends the same payment with the same key, and the wallet moves the money only once.

`bash infra/demo/story.sh` plays this story by itself in a real browser, see [Check it](#check-it).

## After an update

After an update of the code, run these two:

```bash
docker compose up -d --build --wait
docker compose up -d --force-recreate --wait load-balancer
```

The second is needed because NGINX reads its configuration only when it starts, and Compose does not notice that the file has changed. `bash infra/check_platform.sh` notices it.

**Once, if your demo data is from before the change to US dollars**, delete it and start again. Old amounts would otherwise silently count as dollars, see `documentation/adr/0011-us-dollars.md`. **This deletes all demo data: payments, cases, audit logs, waiting events and logins. It cannot be undone.**

```bash
docker compose down -v
docker compose up -d --build --wait
```

Then add the demo customers again with the `psql` command above. A new installation does not need this.

**Once, if you started SafeSend before it had a web app**, import the login settings again with the three commands in `infra/keycloak/README.md`. Until then the login page keeps its old look, and logging out can end on an error page. Everyone must log in again. Payments and cases stay.

**Once, if you started SafeSend before held payments had a summary**, do these in order:

1. Add the line `CASE_SERVICE_CLIENT_SECRET=` with a secret of your own to `.env`. `.env.example` explains it. Without it, every `docker compose` command stops with an error.
2. Run the two commands above.
3. Import the login settings again with the three commands in `infra/keycloak/README.md`. Everyone must log in again. Payments and cases stay.

Until step 3, payments are held and decided as before, but no case gets a summary. The log of the case service then says `Keycloak gave no token`. After the import, open cases get their summary by themselves within a few minutes.

## Choose the fraud rules

SafeSend starts in `SHADOW`: the old rule decides, and the new rules only watch. So no payment ends differently, and `analyst1` can see under "Comparison" where the two differ.

To change which fraud rules decide, set `FRAUD_MODE` in `.env` to `LEGACY`, `SHADOW` or `LIVE`, as `.env.example` explains, and run `docker compose up -d --build --wait` again. `docker compose exec fraud printenv FRAUD_MODE` shows the mode that is running. If you had set `FRAUD_MODE` before `SHADOW` became the default, your setting stays.

### See where the rules differ

```bash
bash infra/demo/rules.sh
```

This sends four cases, 11 payments, through the real system and prints what both sets of rules said. It needs `SHADOW` and runs once per fresh database.

| Case | Payments | Old rule | New rules in `SHADOW` |
|---|---|---|---|
| Normal | 1 of 250.00 | Approves | Approve |
| Account takeover | 1 of 3000.00 | Approves | Review |
| Rapid drain | 6 of 2000.00 | Approves all | Review 1, 2, 3 and 6, approve 4 and 5 |
| Splitting | 3 of 4600.00 | Approves all | Approve 1 and 2, review 3 |

So they agree on 5 and differ on 6. The script first gives customer 1 four accounts, each with 20 invented earlier payments that only the fraud service knows, and customer 2 two accounts to receive money. The comparison counts those 80 as judged by the old rule only.

**Why the rapid drain looks weaker than in the brief:** the brief describes `LIVE`, where the new rules review the first five payments and block the sixth. In `SHADOW` the old rule lets the first ones through. They then count as past payments and raise the sender's average, so 2000.00 soon looks normal. See the limits in `documentation/adr/0008-three-fraud-modes.md`.

## Switch the AI on

The summary of a held payment is put together from the rules, without an AI. An AI from OpenAI can write it instead. It never decides anything, and after any problem the plain summary is used.

**It has not been tried with the real AI yet.** So first run the 10 cases as in `fraud-service/evaluation/README.md`, and only switch it on if all 10 pass. Each call costs money. The amount, score, rules and history totals of a held payment then leave your computer, but no names, IDs or account numbers. When its documentation was read on 28 December 2026, OpenAI did not use such data for training by default, and kept it for up to 30 days in its logs against abuse. **Read its current terms on storage and training first**, because they can change.

Put your own key into `.env` as `OPENAI_API_KEY`, never into a chat or a commit. If your shell already has a variable with this name, Compose uses that one instead. Then:

```bash
docker compose -f docker-compose.yml -f docker-compose.ai.yml up -d --build --wait
```

The second file gives the key and a way to the internet to the fraud service alone. Name both files every time: `docker compose up -d` without the second one switches the AI off again. The reasons are in `documentation/adr/0014-an-ai-writes-the-summary.md`.

## What is open

One published port, `http://localhost:8080`, for your own computer only:

| Address | What it is |
|---|---|
| `/api/transfers`, `/api/transfers/{id}`, `/api/accounts` and `/api/accounts/{id}` | Payments. Every call needs a customer's token |
| `/api/cases?status=OPEN`, `/api/cases/{id}` and `/api/cases/{id}/resolve` | Held payments. Every call needs an analyst's token |
| `/api/set-aside-events` and `/api/set-aside-events/{id}/replay` | Events that a service could not use, and sending one again. Every call needs an analyst's token |
| `/api/fraud/comparison` | Old versus new fraud rules. It needs an analyst's token |
| `/auth/realms/safesend/...` and `/auth/resources/` | Login, only the addresses it needs |

Everything else on this port answers `404`. The Keycloak admin console is closed there on purpose, see `infra/keycloak/README.md`. On Linux, a program on your own computer can still open the containers directly, past the load balancer. ADR 0007 explains this limit. Use `localhost` and not `127.0.0.1`, which is refused.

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
  -d '{"senderAccountId":"11111111-1111-4111-8111-111111111111","recipientAccountNumber":"1000000002","amount":"100.00","currency":"USD"}'
```

The answer is `202`, and `X-Served-By` names the gateway. The token lasts 5 minutes. After a `502`, a `504` or no answer, repeat **only the last command**. It uses the same `KEY`, so the payment is not made twice. If the token has expired, get a new one first, but keep the `KEY`.

## Decide about a held payment with curl

A payment of 5000.00 or more waits for an analyst, with the money reserved. To try it with `curl`, send the payment above with a new `KEY` and the amount `5000.00`. Then log in as `analyst1`, with the password that you set as `DEMO_ANALYST_PASSWORD`:

```bash
read -rsp 'Password of analyst1: ' PASSWORD; echo
TOKEN=$(printf '%s' "$PASSWORD" | curl -s http://localhost:8080/auth/realms/safesend/protocol/openid-connect/token \
  -d grant_type=password -d client_id=safesend-test -d username=analyst1 --data-urlencode password@- \
  | sed -nE 's/.*"access_token":"([^"]+)".*/\1/p')
unset PASSWORD
```

List the open cases, the longest held first. A new one can take a few seconds to appear:

```bash
printf 'Authorization: Bearer %s' "$TOKEN" | curl -s -H @- 'http://localhost:8080/api/cases?status=OPEN'
```

Copy the `id` of a case and read it. The audit log records that you did:

```bash
CASE=the-id-from-the-list
printf 'Authorization: Bearer %s' "$TOKEN" | curl -s -H @- "http://localhost:8080/api/cases/$CASE"
```

Then decide, with `APPROVE` or `REJECT`. This asks for your note, which can be about a customer, so it stays off the command line like the token:

```bash
read -rp 'Why? ' NOTE; NOTE=${NOTE//\\/\\\\}; NOTE=${NOTE//\"/\\\"}
printf 'Authorization: Bearer %s' "$TOKEN" | curl -i "http://localhost:8080/api/cases/$CASE/resolve" \
  -H @- -H 'Content-Type: application/json' -d @<(printf '{"decision":"APPROVE","note":"%s"}' "$NOTE")
```

- `200` means that the decision is saved. The wallet moves or releases the money a moment later.
- A decision is final. Another one for the same case gets `409`.
- After a `502`, a `504` or no answer, repeat only the last command. The same decision with the same note counts once.
- A note with a 10-digit number gets `400`, because it could be an account number.

The reasons are in `documentation/adr/0009-a-person-decides-held-payments.md`.

## Check it

| Command | What it checks | Customer 1 pays |
|---|---|---|
| `bash infra/demo/smoke.sh` | The whole route through the API, the audit logs and the service logs | 5100.00 |
| `bash infra/demo/story.sh` | The story above in a real browser, also a lost answer, logging out, and both balances to the cent | Up to 6030.00 |
| `bash infra/demo/rules.sh` | Where the old and the new fraud rules differ, see [above](#see-where-the-rules-differ) | Nothing from the first account |
| `bash infra/demo/failure.sh` | That no payment is lost or paid twice when fraud, a gateway or the wallet stops. **It stops these containers and starts them again**, which takes about a minute | Nothing from the first account |
| `bash infra/check_platform.sh` | The platform: databases, topics, login settings and networks | Nothing |

`story.sh` needs `curl`, Node 24.24.0 and, once, its test library and browser:

```bash
(cd infra/demo/browser && npm ci && npx playwright install --no-shell chromium)
```

**Customer 1 starts with 10000.00. That is enough for one run of `smoke.sh` or one of `story.sh`, but not for both.** With too little money, each says so and sends nothing. `rules.sh` and `failure.sh` use accounts of their own, so `smoke.sh` still works after them, but `story.sh` does not: it expects one account for each customer, and says so. To run one again, start with a fresh database. **This deletes all demo data: payments, cases, audit logs, waiting events and logins. It cannot be undone.**

```bash
docker compose down -v
docker compose up -d --build --wait
docker compose exec -T postgres psql -U wallet_user -d wallet_db < infra/seed/wallet.sql
```

To go on without deleting anything, log in as `customer2` and send money back to account `1000000001`. From 5000.00, an analyst must approve that too.

If `story.sh` stops halfway, a payment can stay held. Log in as `analyst1` and reject it, and the money is available again. In `infra/demo/browser/test-results/` it leaves screenshots, never of the login page. Amounts and account endings of the demo can be in them, but no password and no token. The next run deletes them. CI does not run `smoke.sh`, `story.sh`, `rules.sh` or `failure.sh`.

## Events that were set aside

An event that a service cannot use is set aside for 30 days, so that it does not hold up the payments behind it, see `documentation/adr/0010-set-bad-events-aside.md`. The case service lists them for analysts, with which service, why and when, but never their content. After the cause is repaired, an analyst sends one again, and the audit log records who did. `case-service/README.md` describes both calls.

**For emergencies**, when the case service itself is down, there is a script. `bash infra/kafka/dead-letters.sh list` shows the same events. `bash infra/kafka/dead-letters.sh replay wallet transfer.scored/3/17` sends one back, and `--all` instead of the position sends all of that service. **A replay with the script is not recorded anywhere**, and the case service still shows the event as open afterwards. Whoever can use Docker here can already do anything with Kafka. `bash infra/check_platform.sh` also tests this command. To test only that, run `bash infra/kafka/test-dead-letters.sh`, which takes about a minute and does not touch your running stack.

## Single points of failure

There are two gateways, so one can stop without stopping SafeSend. These run only once:

| Part | If it stops |
|---|---|
| NGINX | Nothing answers on the published port |
| Keycloak | Nobody can log in. Tokens already issued work until they expire, while the gateways and the services still have the keys |
| PostgreSQL | No payments, no balances and no logins |
| Kafka | Payments are accepted, but wait for their fraud check. Decisions of analysts are saved and wait too |
| Wallet | No payments and no balances. Payments that were already accepted go on when it is back |
| Fraud service | Payments are accepted and wait with their money reserved until it is back |
| Case service | Analysts cannot see or decide anything. Held payments get their case when it is back. After more than 7 days that can take up to a day longer, see `documentation/adr/0015-ask-again-about-waiting-payments.md` |

## Left out on purpose

- **A second wallet.** The brief allows leaving it out. Some diagrams still show the planned design with two.
- **The real AI.** The summary of a held payment is built and tested with a stand-in. It was never tried with a real key.
- **A smaller CI.** It tests every change, but also repeats all tests after each merge.
- **Production safety.** HTTPS, Keycloak's production mode, scans of dependencies and secrets, and deleting technical logs after 14 days. Some other controls still say "Planned" in `policies/` although tests already prove them.

## More

- What to show in two minutes: `documentation/demo-video.md`
- Detailed diagrams: `documentation/c4/`
- What it is: `SAFESEND_PROJECT_BRIEF.md`
- Set it up: `SETUP.md`
- Policies: `policies/`
- Terms and privacy: `legal/`
- Licence: MIT, see `LICENSE`
