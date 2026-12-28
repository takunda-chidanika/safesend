# Third-party software

This is the planned list. Licences can change between versions, so confirm each one against the exact version pinned in the build files before the repository goes public.

| Software | Expected licence | Confirmed for pinned version |
|---|---|---|
| OpenJDK runtime, Eclipse Temurin builds (Java 17, 21 and 25) | GPL 2.0 with Classpath Exception | No |
| Spring Boot | Apache 2.0 | No |
| Spring Cloud Gateway (gateway) | Apache 2.0 | Yes, 5.1.1 |
| Bouncy Castle (gateway, brought in by Spring Cloud) | MIT | Yes, 1.86 |
| Spring Security, with Nimbus JOSE + JWT, which contains Gson (wallet service, gateway, case service) | Apache 2.0 | Yes, 7.2.1 and 10.9.1 |
| Spring Security OAuth 2 client, with Nimbus OAuth 2.0 SDK, Content Type, LangTag and JCIP annotations (case service) | Apache 2.0 | Yes, 7.2.1, 11.38.2, 2.3, 1.7 and 1.0-1 |
| json-smart and accessors-smart (case service, brought in by the Nimbus OAuth 2.0 SDK) | Apache 2.0 | Yes, both 2.6.1 |
| ASM (case service, brought in by accessors-smart) | BSD 3-Clause | Yes, 9.11.1 |
| Hibernate ORM | Apache 2.0 or LGPL 2.1, depending on version | No |
| Flyway Community | Apache 2.0 | No |
| Apache Kafka | Apache 2.0 | No |
| Keycloak | Apache 2.0 | Yes, 26.8.4 |
| PostgreSQL | PostgreSQL Licence | No |
| NGINX. The official Alpine image also holds Alpine packages under their own licences, some of them GPL | BSD 2-Clause | Yes, 1.30.9 |
| Angular (web app) | MIT | Yes, 22.3.4 |
| Angular CLI and build tools (web build only) | MIT | Yes, 22.3.2 |
| Angular Material and CDK (web app) | MIT | Yes, 22.3.5 |
| keycloak-js, RxJS (web app) | Apache 2.0 | Yes, 26.2.5 and 7.8.2 |
| tslib (web app) | 0BSD | Yes, 2.9.1 |
| Roboto font, from `@fontsource/roboto` (web app) | SIL Open Font License 1.1 | Yes, 6.0.1 |
| Vitest, jsdom (web tests only) | MIT | Yes, 5.1.2 and 31.3.0 |
| TypeScript (web build only) | Apache 2.0 | Yes, 6.0.3 |
| Lightning CSS (web build only) | MPL 2.0 | Yes, 1.33.0 |
| caniuse-lite, browser data (web build only) | CC BY 4.0 | Yes, 1.0.30001835 |
| Other libraries the web build and tests bring. None of them is under GPL, AGPL, SSPL or a source available licence | MIT, ISC, Apache 2.0, BSD 2-Clause, BSD 3-Clause, Blue Oak 1.0.0 | Yes, versions in `web/package-lock.json` |
| Playwright, as `@playwright/test` (browser test only) | Apache 2.0 | Yes, 1.66.1 |
| Libraries inside Playwright (browser test only) | MIT, ISC, Apache 2.0, BSD 2-Clause, BSD 3-Clause, Blue Oak 1.0.0, and CC BY 4.0 for caniuse-lite | Yes, versions in the `.LICENSE` files inside the packages |
| Google Chrome for Testing, with Widevine. Each person who runs the browser test downloads it with `npx playwright install`. It is never in this repository or in SafeSend. Accepted by the owner on 27 December 2026 | Google's own terms, not open source as a whole. Its credits list many licences, a few parts under GPL | Partly, 161.0.8219.4. Its credits were not read completely |
| FFmpeg, downloaded together with that browser and not used by the test | LGPL 2.1 or later | Yes, the build that Playwright 1.66.1 downloads |
| Angular skills for coding agents by Google (`.claude/skills/angular-developer`, `.claude/skills/angular-new-app`) | MIT | No |
| FastAPI, with annotated-doc, annotated-types, AnyIO, h11, Pydantic, pydantic-core and typing-inspection | MIT | Yes, 0.168.5 and the versions in `fraud-service/requirements.txt` |
| Uvicorn, Starlette, Click, idna (fraud service) | BSD 3-Clause | Yes, 0.58.0, 1.11.2, 8.5.1 and 3.22 |
| PyJWT (fraud service) | MIT | Yes, 2.15.1 |
| cryptography (fraud service) | Apache 2.0 or BSD 3-Clause | Yes, 51.0.1 |
| OpenSSL, inside cryptography | Apache 2.0 | No, 4.1.1. The package has no licence file for it |
| Rust libraries inside cryptography | MIT, Apache 2.0, BSD 3-Clause, Unicode 3.0 and Apache 2.0 with LLVM exception. One, `self_cell` 1.3.0, is offered under Apache 2.0 or GPL 2.0 and used under Apache 2.0 | Yes, versions in the parts list inside the package |
| cffi, with libffi inside (fraud service) | MIT No Attribution, and MIT for libffi | cffi 2.1.1 yes. libffi no, because the package has no licence file for it |
| pycparser (fraud service) | BSD 3-Clause | Yes, 3.12 |
| aiokafka, asyncpg, OpenTelemetry API (fraud service) | Apache 2.0 | Yes, 0.15.0, 0.32.0 and 1.46.2 |
| OpenAI Python library (fraud service, loaded only if the AI is on) | Apache 2.0 | Yes, 3.76.1 |
| httpx2 and httpcore2, brought in by the OpenAI library (fraud service) | BSD 3-Clause | Yes, 2.18.2 |
| jiter and truststore, brought in by the OpenAI library (fraud service) | MIT | Yes, 0.21.0 and 0.10.5 |
| sniffio, brought in by the OpenAI library (fraud service) | MIT or Apache 2.0 | Yes, 1.3.1 |
| Rust libraries inside jiter | MIT, Apache 2.0, BSD 2-Clause, Unicode 3.0 and Apache 2.0 with LLVM exception. One, `r-efi` 6.0.0, is offered under MIT, Apache 2.0 or LGPL 2.1 and used under MIT | Yes, versions in the parts list inside the package |
| httpx2-jsfetch, only for Python inside a browser. It is in the requirements files but is never installed here | BSD 3-Clause | No, 1.0. Read only from its description on PyPI |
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
