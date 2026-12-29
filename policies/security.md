# Security policy

## Rules

1. **Secrets:** never in code, commits, logs, issues or prompts. A leaked secret is replaced at once, not only deleted.
2. **Access:** give each user, service, database account and agent the least access that works.
3. **Login:** Keycloak only. The gateway and every service check the token themselves. The wallet, the case service and the fraud service also check the role.
4. **Changes:** every change goes through a pull request, CI and the merge gate. High risk needs the owner's approval on the exact commit.
5. **Dependencies:** pin versions, use official sources and add only what is needed. Check the licence as well as known vulnerabilities.
6. **Input:** validate at the edge, use parameterised queries, and return errors that reveal nothing internal.
7. **Exposure:** only the load balancer is reachable, and only from the local machine, until HTTPS and production settings are in place.
8. **Accountability:** the audit log is insert-only.

## Fix times

Critical problems block all other work. High problems are fixed before the next demo. Others are planned with an owner.

## Controls

| Control | Proof | Status |
|---|---|---|
| High-risk changes wait for a human | Test pull request in `SETUP.md` | Not yet proven on GitHub |
| Agents use a limited token | Token settings checked by the owner | Not yet done |
| `401` and `403` on every endpoint | `LoginTest` in the gateway, wallet and case service, `test_comparison_api.py` and `test_summaries_api.py` in the fraud service | Done |
| Dependency vulnerability scan | CI job | Planned |
| Secret scan of full history | Scan report before going public | Planned |
| HTTPS and Keycloak production mode | Deployment check | Planned |
