# Code structure

Every backend service uses the same Spring Boot layout and the same dependency direction. The gateway has no business logic, so it only has `config` and `filter`.

## Java layout

```text
wallet-service/src/main/java/com/safesend/wallet/
  WalletApplication.java
  config/             Spring configuration, security, Kafka setup
  controller/         REST endpoints, thin
    dto/              request and response records
  service/            use cases, transactions
    port/             interfaces for what the use cases need
  domain/             business rules and types, plain Java
  repository/         implements ports with Spring Data JPA
    entity/           JPA entities
  messaging/          Kafka listeners and publishers
  client/             calls to other services
  exception/          maps errors to HTTP problem details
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

The fraud service stays in Python because it holds the AI and later the trained model. It uses the same names:

```text
fraud-service/app/
  main.py  config/  controller/  service/  service/port/
  domain/  repository/  messaging/  client/  exception/
fraud-service/tests/
```

## Who may depend on whom

| Layer | May use |
|---|---|
| domain | Only itself and the standard library |
| service | domain, its own ports |
| controller | service, domain |
| messaging | service, domain |
| repository, client | service.port, domain |
| config | Everything, to wire it together |

The direction always points towards `domain`. The architecture tests in `documentation/templates/` enforce this. Copy one into each service when the service is created.

## Clean code rules

- Names say what a thing does in business language: `reserveFunds`, not `processData`.
- A method does one thing. Past about 20 lines, look for a second method hiding inside.
- Constructor injection only. No field injection.
- Controllers contain no business rules. JPA entities never leave `repository`.
- Domain objects protect their own rules, so an invalid transfer cannot be created.
- No empty catch blocks, no swallowed errors, no `null` returned for a missing value.
- Comments explain why, not what.
- Add an interface only where there is a port to cross. No layers for their own sake.
- Test behaviour, not private methods.
