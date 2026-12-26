# SafeSend - rules for every session and agent

Read `SAFESEND_PROJECT_BRIEF.md` for what to build, `documentation/architecture.md` for how the code is structured, and `policies/` for data, security and AI rules.

## Who does what

- The main session plans, delegates and ships. It does not write service code itself.
- Coders: `spring-coder`, `fraud-coder`, `web-coder`, `platform-coder`.
- Reviewers: `low-risk-reviewer`, `high-risk-reviewer`. They only read. They never fix.
- Every change goes through the `ship-change` skill: branch, code, test, classify, review, pull request.

## Risk and merging

- `.github/risk-policy.json` decides the risk. Anything it does not list as low is HIGH.
- Project documentation is LOW. Code is HIGH unless the policy lists it as low. `CLAUDE.md`, `SETUP.md`, `SECURITY.md`, `.claude/`, `.github/`, `LICENSE`, `legal/`, `policies/` and `documentation/templates/` stay HIGH.
- A reviewer can raise the risk to HIGH. No agent can lower it.
- LOW merges by itself after CI and review pass.
- HIGH waits until Takunda approves it on GitHub. Never approve, bypass or work around that step, and never ask for a way to.
- Never edit `.claude/` or `.github/`. If they need a change, describe it and stop.

## Non-negotiable rules

1. No service reads another service's database.
2. Money is `BigDecimal` in Java and `Decimal` in Python, never a float.
3. Kafka events caused by a database change go through the outbox. The fraud service instead saves its decision, publishes, then commits the offset.
4. Write the test for a money rule before the code.
5. Never weaken, skip or delete a test to make a build pass.
6. No secrets in code, logs, commits or prompts. Never read `.env`.
7. Do not write custom login, password or token code.
8. Do not add services, Kubernetes, a service registry or a config server.
9. Do not name any real company, bank or employer anywhere, including commit messages.
10. Do not invent performance numbers.
11. Use hyphens, never em dashes, in documentation and text.
12. One change per pull request, ideally under 400 changed lines.
13. This is a monorepo. Services share only `contracts/`. Never add a shared business library or a parent build.
14. Agents may point out a problem in `LICENSE`, `legal/` or `policies/`, but wording changes there are always high risk. Never mark a control as done without proof.
15. Ask before adding a dependency under GPL, AGPL, SSPL, a source available licence, or no licence.
16. Explain each distributed systems decision in two or three sentences, so Takunda learns it.
17. Every business action is written to the insert-only `audit_log` of the service that performs it: who, what, which record, the result, when and the correlation ID. A change and its audit entry are saved in the same transaction. Refused attempts are recorded too. Never put names, full account numbers, tokens or request bodies in it. A pull request that adds an action also adds its audit entry and a test for it.
