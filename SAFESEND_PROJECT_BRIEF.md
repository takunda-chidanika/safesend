# SafeSend - project brief

A bank is replacing an old fraud check that looks at one thing: the size of the payment. SafeSend is the replacement. It scores every payment before the money moves, runs safely beside the old check first, and takes over only when the evidence says it is ready.

Clean payments complete in seconds, suspicious ones wait for an analyst, and dangerous ones are blocked.

SafeSend is a working name and the bank is fictional. Demo data only: no real money, customers or provider integrations.

**What this project demonstrates**

| Skill | Where it shows |
|---|---|
| Legacy modernisation | Old and new checks run side by side, then switch over (section 10) |
| Enterprise Java | Spring Boot on Java 17, 21 and 25, JPA, transactions, outbox |
| Security | Keycloak, OAuth 2.0 and OpenID Connect, roles, service accounts (section 5) |
| Availability | Load balancing across two gateways (section 6) |
| Event-driven integration | Kafka, versioned contracts, dead letter topics |
| Quality engineering | Money tests, contract checks, CI gates (section 15) |
| Applied AI with governance | Human decision, audit trail, evaluation set (section 11) |
| Safe use of coding agents | Specialist coders, risk-based review, human approval for high risk (section 17) |
| Cloud and DevOps | Containers and CI now, Terraform next (section 18) |

## 1. Why this needs microservices

| Service | Why it is separate |
|---|---|
| Wallet | Owns money. Must stay correct and available even when fraud checks are down. |
| Fraud | Python, changes often, and scales with payment volume. |
| Cases | Used by human analysts, at human speed. |

The proof: stop the fraud service, keep sending money, start it again, and watch every waiting payment finish with no lost or doubled cents.

## 2. Architecture

```mermaid
flowchart LR
  B[Browser] --> LB[NGINX load balancer]
  LB -- / --> UI[Angular files]
  LB -- /auth --> KC[Keycloak]
  LB -- /api --> G1[Gateway 1]
  LB -- /api --> G2[Gateway 2]
  G1 --> W[Wallet]
  G2 --> W
  G1 --> C[Case service]
  G2 --> C
  G1 --> F[Fraud service]
  G2 --> F
  C -- AI summary --> F
  KC --> KDB[(keycloak_db)]
  W --> WDB[(wallet_db)]
  C --> CDB[(case_db)]
  F --> FDB[(fraud_db)]
  W <--> K{{Kafka}}
  C <--> K
  F <--> K
```

| Part | Stack | Instances |
|---|---|---|
| load-balancer | NGINX, also serves the Angular build | 1 |
| keycloak | Keycloak, PostgreSQL | 1 |
| gateway | Java 21, Spring Cloud Gateway | 2 |
| wallet-service | Java 25, Spring Boot, JPA, Flyway, PostgreSQL | 1 |
| case-service | Java 17, Spring Boot, JPA, Flyway, PostgreSQL | 1 |
| fraud-service | Python, FastAPI, PostgreSQL | 1 |
| Kafka | Single broker, KRaft mode, 6 partitions per topic | 1 |

**Topics:** wallet publishes `transfer.requested`, fraud publishes `transfer.scored`, cases publishes `case.resolved`.

Only the load balancer is published, on `127.0.0.1:8080`. Everything else stays inside the Docker network.

Use one PostgreSQL container with four databases and four users. Each user can reach only its own database. Set a memory limit on every container, because this is around ten containers on one laptop.

Generate the Spring projects from start.spring.io so the Spring Boot and Spring Cloud versions are compatible. Use Maven. Pin every version and image tag.

Each Java service runs on its own Java version, and all use the same Spring Boot release line. This works because services share only JSON event schemas, never compiled code. The rules are in `documentation/architecture.md` and the reasons in `documentation/adr/0002-java-version-per-service.md`.

## 3. The main flow

1. The customer sends money with an `Idempotency-Key` header.
2. In one database transaction, the wallet checks the available balance, reserves the funds, saves the transfer as `PENDING` and writes an outbox row. It returns `202 Accepted`.
3. A relay publishes the outbox row to `transfer.requested`.
4. Fraud scores the transfer, saves the decision and publishes `transfer.scored`.
5. The wallet acts on the decision:
   - `APPROVE`: move the money, status `COMPLETED`
   - `BLOCK`: release the reserved funds, status `REJECTED`
   - `REVIEW`: keep the funds reserved, status `IN_REVIEW`
6. For `REVIEW`, the case service opens a case.
7. The analyst approves or rejects. `case.resolved` tells the wallet to complete or reject the transfer.

This is a choreographed saga. Releasing the reservation is the compensating action.

**Ordering trap:** `case.resolved` can reach the wallet before it has processed `transfer.scored`, because they are different topics. The wallet must accept `case.resolved` from either `PENDING` or `IN_REVIEW`, and must ignore any event for a transfer that is already `COMPLETED` or `REJECTED`.

## 4. APIs

| Method | Path | Role |
|---|---|---|
| POST | `/api/transfers` | customer |
| GET | `/api/transfers` (the newest 20, sent and received) | customer |
| GET | `/api/transfers/{id}` | customer |
| GET | `/api/accounts` (the caller's own) | customer |
| GET | `/api/accounts/{id}` | customer |
| GET | `/api/cases?status=OPEN` | analyst |
| GET | `/api/cases/{id}` | analyst |
| POST | `/api/cases/{id}/resolve` | analyst |
| GET | `/api/set-aside-events` | analyst |
| POST | `/api/set-aside-events/{id}/replay` | analyst |
| GET | `/api/fraud/comparison` | analyst |

Each service publishes an OpenAPI document. Errors use the standard problem details format (RFC 9457).

Every call needs a Keycloak access token.

## 5. Login and security with Keycloak

**Realm:** `safesend`, stored as a JSON file in `infra/keycloak/` and imported at startup, so a fresh clone works without clicking through the admin console.

| Client | Type | Used for |
|---|---|---|
| `safesend-web` | Public, authorization code with PKCE | Angular login |
| `case-service` | Confidential, client credentials | Calling the fraud service for AI summaries |
| `safesend-test` | Password grant, local and CI only | Getting tokens for `curl` and smoke tests |

Roles are `customer`, `analyst` and `internal`. Create two demo customers and one demo analyst with fixed user IDs, so the seeded accounts can point at them. Read all passwords and client secrets from `.env`.

**Rules**

- The gateway and every service validate the token themselves: signature, issuer, expiry and the audience `safesend-api`. No service trusts a user ID sent in a header.
- The gateway passes the token through. The wallet reads the user from the `sub` claim and checks that they own the account.
- `/api/fraud/comparison` needs `analyst`. The AI summary endpoint needs `internal` and has no gateway route.
- Kafka events carry no tokens. They carry the user ID only where the audit log needs it.
- Angular keeps tokens in memory, not in local storage.

**Three traps to expect**

1. **Issuer mismatch.** The browser sees Keycloak at `http://localhost:8080/auth`, but containers reach it at `http://keycloak:8080/auth`. Fix Keycloak's public hostname to the browser address. In each service, check the issuer against that address and fetch the signing keys from the internal one.
2. **Roles are ignored by default.** Keycloak puts realm roles in `realm_access.roles`, which Spring Security does not read. Write one small converter.
3. **Missing audience.** Add an audience mapper to each client, or the audience check rejects every token.

This is a local setup over HTTP in Keycloak's development mode. It is not production security.

## 6. Load balancing

**Built:** two gateways behind NGINX, and one wallet. The second wallet was left out, as section 13 allows. What this section says about two wallets, and about balancing between them, is design only.

There are two layers, and each does a different job:

| Layer | Tool | Balances |
|---|---|---|
| Edge | NGINX | Browser traffic across two gateways |
| Internal | Spring Cloud LoadBalancer in the gateway | Requests across two wallets, from a fixed list in configuration |

Kafka spreads event work by itself: both wallets join one consumer group and share the partitions.

**What two wallets change**

- No state in memory. Tokens carry the identity, and PostgreSQL holds everything else.
- Idempotency keys need a unique constraint in the database, not a check in code.
- Only one wallet runs the outbox relay at a time, using a PostgreSQL advisory lock. Two relays could publish one sender's transfers out of order.
- If the active wallet dies, its database connection closes, the lock is released and the other wallet takes over.

**Settings**

- NGINX skips a failed gateway for a short period. Make it look up container addresses again at runtime, so a restarted gateway is found.
- The gateway health-checks each wallet and stops using one that fails.
- Never retry a `POST` automatically in NGINX or the gateway. The client retries with the same `Idempotency-Key`.
- Add an `X-Served-By` response header with the instance name, for the demo only.

NGINX, Keycloak, PostgreSQL, Kafka, the wallet, the fraud service and the case service are single points of failure here. Say so in the README.

## 7. Events

Every event uses the same envelope:

```json
{
  "eventId": "uuid",
  "type": "transfer.scored",
  "version": 1,
  "occurredAt": "2026-12-27T08:00:00Z",
  "correlationId": "uuid",
  "data": {
    "transferId": "uuid",
    "senderAccountId": "uuid",
    "recipientAccountId": "uuid",
    "amount": "3000.00",
    "currency": "USD",
    "score": 50,
    "decision": "REVIEW",
    "decidedBy": "NEW",
    "reasons": ["AMOUNT_UNUSUAL", "NEW_RECIPIENT"]
  }
}
```

- Partition key: `senderAccountId`, so one sender's transfers stay in order within a topic.
- Amounts are strings in JSON, `BigDecimal` in Java and `Decimal` in Python. Never floats.
- Failed messages are retried three times, then go to a dead letter topic.

## 8. Data

| Database | Tables |
|---|---|
| wallet_db | accounts, transfers, ledger_entries, audit_log, outbox, processed_events |
| fraud_db | transfer_history, decisions (old and new result for each transfer), audit_log |
| case_db | cases, case_notes, audit_log, ai_calls, outbox, processed_events |

- Available balance = balance minus reserved.
- Each completed transfer writes two ledger entries, one debit and one credit. Entries are never updated or deleted.
- Lock both account rows in ID order when completing a transfer, to avoid deadlocks.
- `processed_events` has a unique key on `eventId`, inserted in the same transaction as the change.
- Each service has its own `audit_log`, which records who did what, to which record, with what result and when. This covers every business action, including refused ones. The application only ever inserts into it.
- Account numbers are masked in logs and on screen, showing the last four digits only.
- Fraud keeps its own transfer history, built from events. It never reads the wallet database.

## 9. Fraud rules

| Code | Rule | Points |
|---|---|---|
| NEW_RECIPIENT | Sender has never paid this account | 15 |
| HIGH_VELOCITY | Sixth or later transfer in 10 minutes | 30 |
| AMOUNT_UNUSUAL | More than 5 times the sender's average, with at least 5 past transfers | 35 |
| NEW_ACCOUNT_LARGE | Fewer than 5 past transfers and amount over 3000.00 | 30 |
| JUST_UNDER_LIMIT | Third or later transfer of 4500.00 to 4999.99 in 24 hours | 35 |

Score 0 to 39 is `APPROVE`, 40 to 69 is `REVIEW`, and 70 or more is `BLOCK`.

The average and the past-transfer count use only transfers whose final fraud decision was `APPROVE`. Velocity and just-under-limit count every attempt, including the current one.

Fraud saves each decision under a unique `transferId`, publishes it, then commits the Kafka offset. If the message is delivered again, it republishes the saved decision and does not score twice.

## 10. Replacing the old check safely

The old rule is simple: 5000.00 or more goes to `REVIEW`, everything else is `APPROVE`. That is why fraudsters split payments just under the limit.

One setting, `FRAUD_MODE`, controls the switch:

| Mode | Who decides | What is recorded |
|---|---|---|
| LEGACY | Old rule | Old result |
| SHADOW | Old rule | Both results |
| LIVE | New rules | Both results |

- `decidedBy` in the event says `OLD` or `NEW`, so every payment can be explained later.
- The comparison endpoint returns total payments, how often the two agree, and a list of each disagreement.
- Going back is a configuration change and a restart, not a code change.
- One thing gets worse and must be visible: the new rules do not flag a single large payment from a customer who normally pays large amounts, which the old rule did. Decide whether to keep the old limit as an extra rule, and record why in an ADR.

## 11. AI case summary, with controls

When a case opens, an AI model writes a short summary for the analyst: what happened, which rules fired and what to check next.

- **Human decision:** the AI never approves, blocks or changes a score.
- **Minimum data:** send only the amount, score, reasons and history totals. No names or account numbers.
- **Audit trail:** save the model, prompt version, input, output and time taken in `ai_calls`.
- **Evaluation:** 10 fixed cases checked by script. Every summary must mention each rule that fired and must not invent a number.
- **Fallback:** if the call fails, show a plain summary built from the reason codes.
- The fraud service hosts the summary endpoint behind one Python interface. The case service calls it after saving the case, so a slow model never delays case creation. Keep the key in `.env`.

## 12. Screens

1. **Send money:** balance, form, live status and recent transfers.
2. **Review queue:** open cases, AI summary, approve and reject buttons with a required note.
3. **Old versus new:** the comparison from section 10.

Every screen shows a "Demo, no real money" banner and footer links to the terms of use and privacy notice. AI text is labelled as AI-written. The screens use Angular Material, no other component library, and the theme in `documentation/web-design.md`.

## 13. Weekend plan

A box is ticked only if a test or a script proves it, or if it says how it was checked. The others say what is missing.

### Saturday evening - one logged-in payment, end to end

- [ ] Private repo with the agents and merge gate, following `SETUP.md` (missing: the four checks of its section 4 were not all done on GitHub)
- [x] Docker Compose, Kafka, four databases
- [x] Wallet created on Java 25 and gateway on Java 21, each with its version check (cases on Java 17 follows on Sunday). The check was tried by hand
- [x] Keycloak with the imported realm, clients, roles and demo users
- [x] NGINX in front of two gateways, with token checks in the gateway and wallet
- [x] Event schemas
- [x] Wallet: accounts, reservation, transfer endpoint, outbox relay
- [x] Fraud: consume, apply the old rule, publish
- [x] Wallet: consume the decision, write the ledger entries

**Stop when:** a `curl` request with a Keycloak token goes through the load balancer and moves 100.00 between two accounts through Kafka. The same request without a token returns `401`.

### Sunday morning - the real logic

- [x] The five new rules with unit tests, and the three modes
- [x] Case service, resolve flow and audit log
- [x] Idempotency, processed events, dead letter topics
- [ ] Second wallet, internal load balancing and the single active relay (left out, only the relay's lock is built)
- [x] Role checks on every endpoint
- [ ] Architecture test in every service, and CI green for all of them (the tests exist and pass, but the last CI run on `main` is not green)

**Stop when:** all four demo scenarios in section 14 pass in LIVE mode and CI is green.

### Sunday afternoon - make it visible

- [x] Angular login and the three screens
- [x] AI summary with its fallback (tested with a stand-in, never with the real AI)
- [x] Seed data and both failure demos
- [ ] Demo banner, legal links and the status of each policy control (missing: several controls in `policies/` still say "Planned" although a test proves them)
- [ ] README, C4 diagrams, ADRs and a two-minute recording (missing: the recording, see `documentation/demo-video.md`)

**If time runs short, cut in this order:** AI summary, comparison screen (keep the endpoint), second wallet (keep the two gateways). Never cut login, idempotency, shadow mode or the fraud failure demo.

## 14. Demo scenarios

All seeded history is older than 24 hours.

| Scenario | Setup | Old rule | New rules |
|---|---|---|---|
| Normal | 20 past transfers of 200.00, sends 250.00 to a new recipient | APPROVE | 15, APPROVE |
| Account takeover | 20 past transfers of 200.00, sends 3000.00 to a new recipient | APPROVE | 50, REVIEW |
| Rapid drain | 20 past transfers of 200.00, sends 2000.00 to six new recipients within 10 minutes | APPROVE all | First five 50, REVIEW. Sixth 80, BLOCK |
| Splitting | 20 past transfers of 2000.00, sends 4600.00 to three new recipients in one day | APPROVE all | First two 15, APPROVE. Third 50, REVIEW |

The new scores assume LIVE mode. In SHADOW mode the old rule approves everything here, which changes the sender's average, so later scores in a sequence can differ. Reset the seed data between modes.

Use a separate sender for each scenario, with enough balance to cover every transfer.

`bash infra/demo/failure.sh` plays both failure demos.

### Failure demo 1 - fraud goes down

1. Stop `fraud-service`.
2. Send 20 small normal transfers from 20 different accounts, using a script with a test token for the account owner. All stay `PENDING` with funds reserved.
3. Start `fraud-service`.
4. All 20 finish. Total money across all accounts is unchanged.

### Failure demo 2 - a gateway and the wallet go down

1. Send transfers in a loop and watch `X-Served-By` name both gateways.
2. Stop `gateway-1` while the loop runs. The other gateway answers alone.
3. Stop the wallet for some seconds, then start it again. There is only one, so requests fail until it is back. The script retries them with the same `Idempotency-Key`.
4. Every transfer exists exactly once, and total money is unchanged.

## 15. Quality gates

- [x] The same idempotency key and body twice creates one transfer
- [x] The same key with a different body returns `409`
- [x] The same event delivered twice moves money once
- [x] 50 parallel transfers never overdraw an account
- [x] `case.resolved` arriving before `transfer.scored` ends in the right state
- [x] A rejected transfer releases exactly what it reserved
- [ ] Debits equal credits after every scenario (proven for random payments and the failure demos, not after each of the four cases in section 14)
- [x] No token, an expired token or the wrong audience returns `401`
- [x] A customer cannot open cases or another customer's account
- [ ] A forged user ID header changes nothing (the gateway removes it, which is tested. No test sends one straight to a service)
- [ ] The same idempotency key sent to both wallets at once creates one transfer (left out with the second wallet)
- [ ] Stopping the wallet that runs the relay does not stop events (left out with the second wallet: events wait until it is back)
- [x] In SHADOW mode the new rules never change an outcome
- [x] Every published event matches its JSON schema
- [ ] Each Java service builds, tests and runs on its declared Java version, and the build fails on any other (CI builds and tests each on its version. That the build refuses another one was only tried by hand, and no check reads the version in the running containers)

CI fails if the test of a ticked box fails. Use Testcontainers for the wallet tests, against real PostgreSQL and Kafka.

## 16. Repo layout

This is a monorepo: one repository, with each service built, tested and deployed on its own. Services share only the event schemas. The reasons are in `documentation/adr/0001-monorepo.md`.

```text
safesend/
  .claude/          coder and reviewer agents, ship skill, guard
  .github/          CI, risk policy, merge gate
  load-balancer/    NGINX configuration
  gateway/
  wallet-service/
  case-service/
  fraud-service/
  web/
  contracts/        JSON schema for each event
  infra/            database setup, seed data, Keycloak realm
  documentation/
    architecture.md code structure for every service
    c4/
    adr/            one page per decision
    requirements.md user stories with acceptance criteria
  legal/            terms, privacy, checklist before real use
  policies/         data, security, AI use, incidents
  LICENSE  SECURITY.md  CONTRIBUTING.md  CODE_OF_CONDUCT.md  THIRD_PARTY_NOTICES.md
  CLAUDE.md
  SETUP.md
  docker-compose.yml
  .env.example
  README.md
```

The decisions are in `documentation/adr/`.

## 17. How the agents build it

The rules are in `CLAUDE.md`, and the code structure is in `documentation/architecture.md`.

| Agent | Job |
|---|---|
| spring-coder | Wallet, cases and gateway |
| fraud-coder | Fraud rules and AI summary, in Python with the same layers |
| web-coder | Angular |
| platform-coder | Docker, NGINX, Keycloak, Kafka, schemas and seed data |
| low-risk-reviewer | Reviews low-risk changes and escalates wrong classifications |
| high-risk-reviewer | Deep review, then prepares the decision for the human |
| Explore, log-reader | Search the code and shorten long logs. They only read |

The models and pictures are in `documentation/agents/README.md`.

1. Build in the order of section 13. Do not start a block until the previous "Stop when" passes.
2. Every change goes through the `ship-change` skill, one small pull request at a time.
3. `.github/risk-policy.json` sets the risk. Project documentation is low. Anything not listed as low is high.
4. Low risk merges after review and CI. High risk merges only after the repository owner approves the exact commit.

## 18. Next weekend

In this order:

1. Terraform for Azure: a managed load balancer, container hosting, managed PostgreSQL and secrets. Check costs first and destroy it after the demo.
2. Tracing across services with OpenTelemetry
3. Harden Keycloak: production mode, HTTPS and two-step login for analysts
4. Mule account detection (needs a new `transfer.completed` event)
5. Clean-up job for expired data, plus dependency and secret scans in CI
6. A review step for blocked payments, so no customer is rejected by a machine alone
7. A trained model, introduced through the same SHADOW mode

## First prompt for Claude Code

> Read CLAUDE.md, SAFESEND_PROJECT_BRIEF.md and documentation/architecture.md. Plan only the Saturday evening block from section 13 as a list of small pull requests, each with its coder agent and expected risk. Show me the list in ten lines or fewer and wait. After I agree, use the ship-change skill for the first one.
