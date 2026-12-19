# Rate Limiting, Actors, Streams & Background Job Diagrams

## Redis Atomic Lua Token-Bucket Algorithm
```mermaid
flowchart TD
    REQ[Request arrives] --> LUA[Redis EVAL TokenBucketLua]
    LUA --> TIME[Read Redis server TIME]
    TIME --> STATE{Bucket exists?}
    STATE -- No --> INIT[tokens = capacity, last_ts = now]
    STATE -- Yes --> REFILL[tokens = min capacity, tokens + elapsed * refill_rate]
    INIT --> CHECK{tokens >= cost?}
    REFILL --> CHECK
    CHECK -- Yes --> DEC[tokens -= cost, HSET + EXPIRE, return allowed=1]
    CHECK -- No --> REJ[retry_after = ceil cost-tokens / refill_rate, return allowed=0]
    LUA -.->|Redis Outage| FAIL{policy.failClosed?}
    FAIL -- True --> D429[Reject: 429 / Retry-After 5s]
    FAIL -- False --> PASS[Degrade Open: Allow]
```

## Akka Actor Supervision Hierarchy (Request Path + Background Workers)
```mermaid
flowchart TD
    SYS[Play ActorSystem] --> JOBSUP[JobSupervisionActor: OneForOneStrategy 5/1m]
    SYS --> SUP[WorkerPoolSupervisor: OneForOneStrategy 5/1m]
    SYS --> POLLER[JobPollerActor: Timers + inFlightClaims + KillSwitch Registry]

    CTRL[JobController] -->|ForwardToJob: atomic forward| JOBSUP
    JOBSUP -->|NormalActor / ReadOnlyActor| JE1[JobEntityActor: jobId-1]
    JOBSUP -->|NormalActor / ReadOnlyActor| JE2[JobEntityActor: jobId-2]
    JE1 -.->|5m ReceiveTimeout| PASSIV[Passivate: context.stop]

    SUP -->|RoundRobinRouter + DeathWatch| W1[TaskWorkerActor 1]
    SUP -->|RoundRobinRouter + DeathWatch| W2[TaskWorkerActor N]
    W1 -.->|IllegalArgumentException| RESUME[Resume]
    W2 -.->|Terminated| REPLACE[Spawn Replacement Worker]
```

## Persistent Job Lifecycle State Machine
```mermaid
stateDiagram-v2
    [*] --> QUEUED: POST /api/v1/jobs (202 Accepted, Upload READY verified)
    QUEUED --> RUNNING: claimNextJob (FOR UPDATE SKIP LOCKED, version+1)
    QUEUED --> CANCELLED: POST /cancel (via JobSupervisionActor)
    RUNNING --> COMPLETED: Stream succeeds (WHERE version = expected)
    RUNNING --> QUEUED: Transient error & attempts < maxAttempts (backoff)
    RUNNING --> QUEUED: Lease expired (requeueExpiredLeases)
    RUNNING --> FAILED: Exhausted attempts or permanent error
    RUNNING --> CANCELLED: POST /cancel (KillSwitch aborts stream)
    FAILED --> QUEUED: POST /retry (via JobSupervisionActor, version+1)
    COMPLETED --> [*]
    CANCELLED --> [*]
```

## Akka Streams Batch Processing Pipeline (Lock-Contention-Free)
```mermaid
flowchart LR
    OPEN[ObjectStorageService.openSource] --> FRAME[Framing.delimiter LF 64KB]
    FRAME --> KS[UniqueKillSwitch]
    KS --> VAL[Decode & Validate CSV: Play Json.obj]
    VAL --> BUF[Bounded Buffer: Backpressure]
    BUF --> GRP[groupedWithin 500 / 2s]
    GRP --> WRITE[mapAsync parallelism: Check Cancelled -> JDBC addBatch ON CONFLICT DO NOTHING -> insertJobErrors]
    WRITE --> PROG[mapAsync 1: updateProgress WHERE version=expected]
    PROG --> AGG[Sink.fold BatchOutcome]
```

## Circuit Breaker State Machine
```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN: consecutiveFailures >= maxFailures
    OPEN --> HALF_OPEN: resetTimeout elapsed
    HALF_OPEN --> CLOSED: trial call succeeds
    HALF_OPEN --> OPEN: trial call fails or times out
```
