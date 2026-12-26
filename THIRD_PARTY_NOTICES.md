# Third-party software

This is the planned list. Licences can change between versions, so confirm each one against the exact version pinned in the build files before the repository goes public.

| Software | Expected licence | Confirmed for pinned version |
|---|---|---|
| OpenJDK runtime, Eclipse Temurin builds (Java 17, 21 and 25) | GPL 2.0 with Classpath Exception | No |
| Spring Boot, Spring Cloud Gateway | Apache 2.0 | No |
| Hibernate ORM | Apache 2.0 or LGPL 2.1, depending on version | No |
| Flyway Community | Apache 2.0 | No |
| Apache Kafka | Apache 2.0 | No |
| Keycloak | Apache 2.0 | No |
| PostgreSQL | PostgreSQL Licence | No |
| NGINX | BSD 2-Clause | No |
| Angular | MIT | No |
| Angular Material and CDK | MIT | No |
| Roboto font | SIL Open Font License 1.1 | No |
| Angular skills for coding agents by Google (`.claude/skills/angular-developer`, `.claude/skills/angular-new-app`) | MIT | No |
| FastAPI | MIT | No |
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
