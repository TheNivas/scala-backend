# AGENTS.md — Persistent Coding Agent Instructions

1. Preserve the modular monolith boundaries: controllers thin, services own business logic, repositories own Slick/SQL.
2. Never commit secrets, `.env`, or production credentials.
3. Never use `Await.result`, `null`, or blocking calls on Akka's default dispatcher.
4. Keep Akka 2.6.20 imports isolated under `app/actors/` and `app/streams/` for future Apache Pekko migration.
5. Run `sbt scalafmtCheckAll`, `sbt compile`, and `sbt test` before committing any milestone.
