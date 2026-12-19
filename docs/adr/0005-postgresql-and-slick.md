# ADR 0005: PostgreSQL 16 and Slick
- **Status:** Accepted
- **Decision:** Use PostgreSQL 16 with Slick `DBIO` transactions, HikariCP, and native SQL features (`FOR UPDATE SKIP LOCKED`, `ON CONFLICT DO NOTHING`, partial indexes, JSONB).
