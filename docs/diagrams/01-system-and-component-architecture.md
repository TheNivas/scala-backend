# System & Component Architecture Diagrams

## High-Level System Architecture
```mermaid
flowchart TB
    subgraph Clients
        API[API / M2M Clients]
        WEB[Browser Clients]
    end

    subgraph Edge
        LB[Reverse Proxy / Ingress TLS]
    end

    subgraph AppCluster["Play 2.9 / Scala 2.13 Modular Monolith (Replicas N)"]
        FILTERS[Correlation, W3C TraceContext, CORS & Security Headers]
        AUTH[AuthenticatedAction + AuthorizationAction: Privilege ADT]
        RL[Redis Lua Rate Limiter]
        CTRL[Modular Sub-Routers + Typed ApiDtos Controllers]
        JOBSUP[JobSupervisionActor -> JobEntityActor]
        UPLOAD[UploadController: Direct / Presigned / Multipart]
        POLLER[JobPollerActor + inFlightClaims + Lease Heartbeat]
        STREAM[Akka Streams Batch Pipeline]
    end

    subgraph DataPlane
        PG[(PostgreSQL 16 + HikariCP)]
        REDIS[(Redis 7 AOF)]
        S3[(AWS S3 / Local MinIO)]
        KC[Keycloak 26.1 OIDC]
    end

    subgraph Observability
        PROM[Prometheus]
        GRAF[Grafana]
        LOGS[JSON Logs + traceId/spanId -> Stdout]
    end

    API & WEB --> LB --> FILTERS --> AUTH --> RL --> CTRL
    WEB <--> KC
    CTRL --> JOBSUP --> PG
    CTRL --> PG
    RL --> REDIS
    UPLOAD --> S3
    API -.->|Direct-to-S3 Presigned PUT / Multipart| S3
    POLLER --> PG
    POLLER --> STREAM --> PG
    STREAM -->|Streaming GetObject| S3
    AppCluster -->|/metrics| PROM --> GRAF
    AppCluster --> LOGS
```

## Component Boundary Diagram
```mermaid
flowchart LR
    HTTP[HTTP Layer: Sub-Routers + Filters + Actions] --> CTRL[Controllers + ApiDtos]
    CTRL --> SEC[Security: JwtService / OidcClient / PasswordHasher]
    CTRL --> RL[RedisRateLimiter]
    CTRL --> STORE[ObjectStorageService Port]
    CTRL --> JOBSUP[JobSupervisionActor]
    JOBSUP -->|ForwardToJob| JOBENT[JobEntityActor]
    JOBENT --> REPO[Repository Contracts]
    CTRL --> REPO
    REPO --> SLICK[Slick DAOs: Lifted + Plain SQL + JDBC Batch]
    SLICK --> PG[(PostgreSQL)]
    STORE --> LOCAL[LocalPresignedStorageService]
    STORE --> S3[S3PresignedStorageService]
    LIFE[JobWorkerLifecycle] --> POLLER[JobPollerActor]
    POLLER --> PIPE[JobStreamPipeline]
    PIPE --> REPO
    PIPE --> STORE
```
