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

- Detailed diagrams: `documentation/c4/`
- What it is: `SAFESEND_PROJECT_BRIEF.md`
- Set it up: `SETUP.md`
- Policies: `policies/`
- Terms and privacy: `legal/`
- Licence: MIT, see `LICENSE`
