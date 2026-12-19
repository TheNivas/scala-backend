# Akka Actors & Supervision Architecture

All Akka 2.6.20 actors are isolated under `app/actors/` to keep domain/repository layers framework-agnostic and simplify future Apache Pekko migration.

## 1. Controller-to-DB Supervision Layer (`JobSupervisionActor` -> `JobEntityActor`)
- **Binding:** `JobSupervisionActor` is bound via `AkkaGuiceSupport` (`bindActor[JobSupervisionActor]("job-supervision-actor")`) in `PlatformModule`.
- **Atomic Forwarding (`ForwardToJob`):** `JobController` sends `JobSupervisionActor.ForwardToJob(jobId, actorType, cmd)`. The supervisor resolves or spawns the child `JobEntityActor` (`NormalActor` or `ReadOnlyActor`) and calls `child.forward(cmd)` in a single actor turn—eliminating any passivation race between `GetChild` and `ask`.
- **Passivation:** Each `JobEntityActor` sets `context.setReceiveTimeout(5.minutes)` and calls `context.stop(self)` on `ReceiveTimeout`, keeping heap usage bounded.
- **Supervision:** `OneForOneStrategy(maxNrOfRetries = 5, withinTimeRange = 1.minute)` (`Resume` on `IllegalArgumentException`, `Restart` on `Exception`).
- **Async Safety:** `JobEntityActor` captures `val replyTo = sender()` and uses `pipeTo(replyTo)(self)` (with `import context.dispatcher`), never mutating actor state in `Future` callbacks.

## 2. Background Job Poller (`JobPollerActor` + `JobWorkerLifecycle`)
- Started eagerly at boot via Guice (`asEagerSingleton()`) and stopped gracefully via `ApplicationLifecycle.addStopHook` (`StopPolling`).
- Enforces strict concurrency via `activeJobs.size + inFlightClaims < maxConcurrentJobs`.
- Manages per-job `UniqueKillSwitch` handles and periodic lease-renewal heartbeats.

## 3. General Task Worker Pool (`WorkerPoolSupervisor` + `TaskWorkerActor`)
- Round-robin router with `DeathWatch` automatic worker replacement on `Terminated`.
- Offloads blocking/compute work to `BlockingExecutionContext` and replies via `pipeTo`.
