# Code structure

Every backend service uses the same Spring Boot layout and the same dependency direction. The gateway has no business logic, so it only has `config`, `filter` and `exception`.

## Java layout

```text
wallet-service/src/main/java/com/safesend/wallet/
  WalletApplication.java
  controller/         REST endpoints, thin
  dto/                request and response records
  service/            interfaces of the use cases
    impl/             their implementations, with the transactions
  domain/             business rules and types, plain Java
  enums/              enums, plain Java
  repository/         reads and saves data, with Spring Data JPA inside
  entity/             JPA entities, used only by repository
  messaging/          Kafka listeners and the outbox relay
  client/             calls to other services
  exception/          maps errors to HTTP problem details
  config/             Spring configuration, security, Kafka setup
```

Tests mirror the same packages under `src/test/java`. Migrations live in `src/main/resources/db/migration`.

## Java versions

| Service | Java |
|---|---|
| wallet-service | 25 |
| gateway | 21 |
| case-service | 17 |

- Each service has a `.java-version` file holding only the number. `java.version` in its `pom.xml` and the Java version of its container image must match it.
- Each `pom.xml` uses the Maven Enforcer plugin to require exactly that major version. Without it, a newer JDK can compile code for Java 17 but run the tests on itself, so the tests prove nothing about Java 17.
- Choose the JDK for each build. On Ubuntu, for the case service: `JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./mvnw -B verify`. Change the path for the other services.
- Do not copy newer syntax into an older service. Pattern matching in `switch` and virtual threads became final in Java 21, so the case service cannot use them.
- Check that the pinned ArchUnit and Testcontainers versions work on each service's Java version.

The reasons are in `documentation/adr/0002-java-version-per-service.md`.

## Python layout

The fraud service stays in Python because it holds the AI and later the trained model. It uses the same folders as the Java services. A folder exists only once something is in it:

```text
fraud-service/app/
  main.py             wires the layers together
  controller/         REST endpoints, thin
  dto/                request and response shapes
  service/            interfaces, as typing.Protocol
    impl/             their implementations
  domain/  enums/     business rules and types, plain Python
  repository/         PostgreSQL access, with migrations/ inside
  messaging/          Kafka consumer and publisher
  client/             calls to other systems, such as Keycloak
  config/             settings, logging and the daily job
  exception/          turns errors into problem details
fraud-service/tests/
```

## Who may depend on whom

A request goes `controller` to `service` to `repository` to `entity`. Services call the repository classes directly.

| Layer | May use |
|---|---|
| enums | Only the standard library |
| domain | enums |
| dto, entity | domain, enums |
| repository | entity, domain, enums |
| client | domain, enums |
| service | repository, client, dto, domain, enums |
| controller | service, dto, domain, enums |
| messaging | service, domain, enums, and the outbox in repository |
| config | Everything, to wire it together |

The money rules in `domain` know nothing about Spring, HTTP or the database. The architecture tests in `documentation/templates/` enforce this. Copy one into each service when the service is created.

The Python service is stricter: its `service` never imports `repository` or `client`. The interfaces it needs are in `service/`, next to those of the use cases, and its own template checks that.

## How the case service gets a summary

A summary only helps the analyst, so no payment and no decision ever waits for it.

- **A job asks, not the Kafka listener.** `SummaryService` looks for open cases without a summary and asks the fraud service through `client/`. The call happens outside any database transaction, so a slow answer holds no lock and no connection.
- **The job has a thread of its own**, `summaryThread`. The other `@Scheduled` methods share one thread with the outbox relay, which sends the analysts' decisions to the wallet. Anything that calls another service must not run on that shared thread. The second exception is `replayThread`, which sends set-aside events again: Kafka can take 30 seconds to refuse each one.
- **The summary and its audit entry are saved in one transaction**, under the same lock on the case that a decision takes. So two copies of the service save one summary, and one that arrives after the decision is dropped.
- **It is in its own table**, `case_summaries`, because a decided case can never change, but a summary is kept for at most 30 days.

**Service login.** A service that calls another one logs in at Keycloak as itself, with the client credentials of its own client. Its token has the role `internal`, which no person has. The called service checks it like any other token. Spring's own library fetches and replaces the token, and `config/` wires it into the HTTP client, so `client/` never sees it. The case service calling the fraud service is the only such call.

## Clean code rules

- Names say what a thing does in business language: `reserveFunds`, not `processData`.
- A method does one thing. Past about 20 lines, look for a second method hiding inside.
- Constructor injection only. No field injection.
- Controllers contain no business rules. JPA entities never leave `repository`.
- Domain objects protect their own rules, so an invalid transfer cannot be created.
- No empty catch blocks, no swallowed errors, no `null` returned for a missing value.
- Comments explain why, not what.
- Each service is an interface in `service/` with its class in `service/impl/`, and callers use only the interface. Elsewhere, add an interface only when it has two implementations.
- REST endpoints use the API versioning built into Spring, with the `API-Version` header. A breaking change is a new version beside the old one.
- Test behaviour, not private methods.
