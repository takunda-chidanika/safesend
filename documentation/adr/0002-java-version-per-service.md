# 2. Let each Java service choose its own Java version

**Status:** accepted, 26 December 2026

**Context:** SafeSend has three Spring Boot applications. They share only JSON event schemas, so nothing forces them onto the same Java version.

**Decision:** the wallet runs on Java 25, the gateway on Java 21 and the case service on Java 17. All three are long-term support versions. Every service uses the same Spring Boot release line. Each service declares its version, and its build fails on any other.

**Why:** it proves the services are independent. In a real organisation services rarely upgrade together, and here one can move to a newer Java version without touching the others.

**Cost:** three runtimes to patch, test and store as container images. Developers must switch JDKs, and code cannot always be copied between services. With one team and no upgrade to stage, a single version would be simpler. We accept the cost because showing this independence is a goal of the project.

**Trap:** a shared Java library would end this freedom, because it would have to be compiled for the oldest version in use. That is one more reason to share only `contracts/`.
