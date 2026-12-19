# Resilience & Fault Tolerance Architecture

- **Circuit Breakers (`ResiliencePolicies.createCircuitBreaker`):** Akka `CircuitBreaker` with configurable `maxFailures`, `callTimeout`, and `resetTimeout`.
- **Bounded Retries (`RetryPolicy`):** Exponential backoff with jitter (`jitterFactor = 0.2`) restricted strictly to transient errors via `isRetryable` predicate.
- **Bulkheads:** Dedicated `blocking-io-dispatcher` (`fixed-pool-size = 16`) prevents blocking I/O (BCrypt, file ops, S3 SDK calls) from starving Play's HTTP thread pool.
- **Coordinated Shutdown:** `JobWorkerLifecycle` stops claiming new jobs; `RedisRateLimiter` and `S3PresignedStorageService` close connections in `ApplicationLifecycle.addStopHook`.
