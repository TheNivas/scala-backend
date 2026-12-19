# Contributing to `scala-backend-platform`

## Engineering Standards
- Preserve modular monolith boundaries: controllers thin, services own business logic, repositories own Slick/SQL, domain models remain framework-agnostic.
- Never use `null`, `Await.result`, `Thread.sleep`, or blocking I/O on Akka's default dispatcher. Use `BlockingExecutionContext` for blocking calls.
- Never commit `.env`, secrets, private keys, or build artifacts.
- Do not modify already-applied Play Evolutions (`1.sql`, `2.sql`, `3.sql`); always add a new numbered migration.

## Pre-Commit Checklist
```bash
sbt scalafmtCheckAll
sbt clean compile Test/compile test
git diff --check
```

## Commit Convention
Use Conventional Commits: `feat:`, `fix:`, `docs:`, `test:`, `ci:`, `build:`, `refactor:`, `chore:`.
