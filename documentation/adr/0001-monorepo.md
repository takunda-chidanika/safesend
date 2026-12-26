# 1. Use one repository for all services

**Status:** accepted, 26 December 2026

**Context:** one person and a set of coding agents build three business services, a gateway, a web app and shared event contracts.

**Decision:** keep everything in one repository. Each service stays independent: its own build file, tests, container image and database. There is no shared business code and no parent build. Services share only the event schemas in `contracts/`.

**Why:** one clone runs the whole system, one set of rules covers every agent, and a contract is easy to check against all its users.

**Cost:** it is easier to couple services by accident, and CI can become slow. Architecture tests and the "no shared code" rule address the first. CI builds only the affected services to address the second.

**Trap:** a monorepo does not mean services deploy together. Old and new versions still run side by side, so event changes must stay backward compatible. Ship them in separate pull requests: consumers accept the new version first, then producers send it.
