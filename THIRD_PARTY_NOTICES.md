# Third-party software

This is the planned list. Licences can change between versions, so confirm each one against the exact version pinned in the build files before the repository goes public.

| Software | Expected licence | Confirmed for pinned version |
|---|---|---|
| OpenJDK runtime, Eclipse Temurin builds (Java 17, 21 and 25) | GPL 2.0 with Classpath Exception | No |
| Spring Boot | Apache 2.0 | No |
| Spring Cloud Gateway (gateway) | Apache 2.0 | Yes, 5.1.1 |
| Bouncy Castle (gateway, brought in by Spring Cloud) | MIT | Yes, 1.86 |
| Spring Security, with Nimbus JOSE + JWT, which contains Gson (wallet service, gateway, case service) | Apache 2.0 | Yes, 7.2.1 and 10.9.1 |
| Hibernate ORM | Apache 2.0 or LGPL 2.1, depending on version | No |
| Flyway Community | Apache 2.0 | No |
| Apache Kafka | Apache 2.0 | No |
| Keycloak | Apache 2.0 | Yes, 26.8.4 |
| PostgreSQL | PostgreSQL Licence | No |
| NGINX. The official Alpine image also holds Alpine packages under their own licences, some of them GPL | BSD 2-Clause | Yes, 1.30.9 |
| Angular | MIT | No |
| Angular Material and CDK | MIT | No |
| Roboto font | SIL Open Font License 1.1 | No |
| Angular skills for coding agents by Google (`.claude/skills/angular-developer`, `.claude/skills/angular-new-app`) | MIT | No |
| FastAPI, with annotated-doc, annotated-types, AnyIO, h11, Pydantic, pydantic-core and typing-inspection | MIT | Yes, 0.168.5 and the versions in `fraud-service/requirements.txt` |
| Uvicorn, Starlette, Click, idna (fraud service) | BSD 3-Clause | Yes, 0.58.0, 1.11.2, 8.5.1 and 3.22 |
| aiokafka, asyncpg, OpenTelemetry API (fraud service) | Apache 2.0 | Yes, 0.15.0, 0.32.0 and 1.46.2 |
| typing-extensions (fraud service) | PSF License 2.0 | Yes, 4.16.0 |
| pytest, jsonschema, and the MIT libraries they and Testcontainers bring: attrs, charset-normalizer, iniconfig, jsonschema-specifications, pluggy, referencing, rpds-py, urllib3 (fraud tests only) | MIT | Yes, versions in `fraud-service/requirements-dev.txt` |
| Testcontainers for Python, pytest-asyncio, docker, requests (fraud tests only) | Apache 2.0 | Yes, 4.16.0, 1.5.0, 7.2.0 and 2.34.2 |
| packaging (fraud tests only) | Apache 2.0 or BSD 2-Clause | Yes, 26.4 |
| Pygments, wrapt, python-dotenv (fraud tests only) | BSD 2-Clause, BSD 2-Clause, BSD 3-Clause | Yes, 2.21.1, 2.5.2 and 1.2.5 |
| certifi (fraud tests only) | MPL 2.0 | Yes, 2026.11.20 |
| Excalifont, Lilita One and Nunito fonts (embedded in `documentation/system-design.svg`) | SIL Open Font License 1.1 | No |
| Testcontainers, ArchUnit (tests only) | MIT, Apache 2.0 | No |
| json-schema-validator by networknt (tests only) | Apache 2.0 | Yes, 3.0.9 |
| JUnit (tests only) | EPL 2.0 | Yes, 6.1.3 |
| Apache Tomcat, HikariCP, Jackson, Micrometer (inside Spring Boot) | Apache 2.0 | No |
| Logback (inside Spring Boot) | EPL 2.0 or LGPL 2.1, used under EPL | Yes, 1.6.8 |
| AspectJ Weaver (inside Spring Boot) | EPL 2.0 | Yes, 1.9.27 |
| Jakarta Annotations and Transactions APIs (inside Spring Boot) | EPL 2.0 or GPL 2.0 with Classpath Exception, used under EPL | Yes, 3.0.0 and 2.0.1 |
| springdoc-openapi with Swagger UI | Apache 2.0 | No |
| PostgreSQL JDBC driver | BSD 2-Clause | Yes, 42.7.15 |
| Python image, jsonschema (contract check only) | PSF License 2.0, MIT | No |

Product names belong to their owners. Using them here does not suggest endorsement.

**Rule:** ask the repository owner before adding anything under GPL, AGPL, SSPL, a "source available" licence, or no licence at all.
