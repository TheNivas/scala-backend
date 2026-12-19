# ADR 0001: Modular Monolith Architecture

- **Status:** Accepted
- **Context:** The platform requires strong transactional consistency across auth, RBAC, and durable background jobs without distributed-transaction overhead.
- **Decision:** Build as a modular monolith with strict package boundaries (`controllers`, `services`, `repositories/contracts`, `repositories/slick`, `actors`, `streams`, `security`).
- **Consequences:** Simpler deployment, single PostgreSQL transaction boundary, and clear seams if a subsystem ever needs extraction.
