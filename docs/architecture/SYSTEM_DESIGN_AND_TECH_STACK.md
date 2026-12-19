# System Design, Tech Stack & Upload Architecture Guide

## 1. Technology Stack & Engineering Rationale

| Layer | Chosen Technology | Exact Version | Why We Chose It |
|---|---|---|---|
| Language | Scala 2.13 | 2.13.16 | Strong static type system, ADTs (`sealed trait`), immutability, mature Play 2.9 / Akka 2.6 ecosystem. |
| Runtime | Java LTS | 21 | Modern G1GC/ZGC, container-aware memory flags (`MaxRAMPercentage=75.0`). |
| Web Framework | Play Framework | 2.9.6 | Non-blocking Akka HTTP core, Akka Streams `BodyParser`/`Accumulator`, modular `.routes` compiler, Guice DI. |
| Concurrency | Akka Actors & Streams | 2.6.20 | Explicit Reactive Streams backpressure, `OneForOneStrategy` supervision, `KillSwitch`. Isolated under `app/actors` & `app/streams` for future Apache Pekko migration. |
| Primary DB | PostgreSQL | 16 | ACID transactions, `FOR UPDATE SKIP LOCKED` durable job queues, `ON CONFLICT DO NOTHING` idempotency, JSONB, partial indexes. |
| DB Access | Play Slick + HikariCP | 5.4.0 / 5.1.0 | Composable async `DBIO` transactions (`.transactionally`), HikariCP connection pooling. |
| Object Storage | AWS SDK v2 S3 + Local Port | 2.61.1 | Unified `ObjectStorageService` port supporting Local Disk, AWS S3, and MinIO across Direct, Presigned Single-Part, and Multipart uploads. |
| Distributed State | Redis + Lettuce | 7 / 6.5.2.RELEASE | Atomic Lua scripts (`EVAL`) using Redis `TIME` for clock-skew-free distributed token-bucket rate limiting. |
| Auth / Identity | Nimbus JOSE+JWT, BCrypt, Keycloak | 9.47 / 0.4 / 26.1 | Strict JWT algorithm allow-list, BCrypt on dedicated blocking dispatcher, PKCE S256 OIDC, opaque rotating refresh tokens. |
| Observability | Prometheus, Grafana, Logstash | 0.16.0 / 11.3 / 7.4 | Low-cardinality route-template histograms, JSON structured logs with W3C `traceId`, `spanId`, and `requestId` propagated via `MdcPropagatingExecutionContext`. |

---

## 2. Upload Strategy Comparison — Direct vs. Presigned Single-Part vs. Multipart

| Dimension | Direct Upload (`POST /uploads/direct`) | Presigned Single-Part (`POST /uploads/presign`) | Presigned Multipart (`POST /uploads/multipart/*`) |
|---|---|---|---|
| **Best File Size** | `< 100 MiB` | `10 MiB – 5 GiB` (S3 single PUT cap) | `100 MiB – 5 TiB` (up to 10,000 parts) |
| **App Server Bandwidth** | Passes through Play (`O(1)` heap stream) | **Zero** in S3 mode (client -> S3 direct) | **Zero** in S3 mode (parallel client -> S3) |
| **Round Trips** | 1 HTTP call (`READY` immediately) | 3 calls (Presign -> PUT -> Complete) | `N + 2` calls (Initiate -> N Part PUTs -> Complete) |
| **Resumability** | No (retry whole file) | No (retry whole file) | **Yes** — retry only failed part numbers |
| **Parallelism** | Single TCP stream | Single TCP stream | **High** — upload 4–16 chunks concurrently |
| **Integrity Check** | Streaming SHA-256 computed by Play | S3 `HeadObject` ETag + optional SHA-256 | Per-part ETag + S3 `CompleteMultipartUpload` verification |
| **Cleanup on Failure** | Temp file deleted in `recoverWith` | S3 Lifecycle rule / DB expiry reaper | `POST /abort` calls `AbortMultipartUpload` + S3 lifecycle rule |

---

## 3. "Why This Instead of That" — Key System Design Comparisons

1. **Modular Monolith vs. Microservices:** Single PostgreSQL ACID transaction boundary across Auth, RBAC, Uploads, and Jobs; zero distributed Saga overhead; clean Guice port seams (`ObjectStorageService`, `JobRepository`) for future extraction.
2. **PostgreSQL `FOR UPDATE SKIP LOCKED` vs. Kafka/RabbitMQ:** Eliminates dual-write bugs (no Outbox pattern required), supports rich ad-hoc status/progress queries, and gives built-in lease expiry recovery for coarse-grained 100k-record batch jobs.
3. **Redis Atomic Lua Token Bucket vs. Fixed Window / In-Memory:** Single network hop, race-free under concurrency, eliminates 2x boundary bursts, and supports per-endpoint **fail-closed** (auth/uploads/jobs) vs. **fail-open** (reads) degradation.
4. **Opaque Rotating Refresh Tokens vs. Long-Lived Stateless JWTs:** Enables instant revocation and transactional reuse detection (`SELECT ... FOR UPDATE`), committing token-family revocation even when returning `401 Unauthorized`.
5. **Isolated Akka 2.6.20 vs. Immediate Pekko Rewrite:** Matches Play 2.9.6 cleanly while keeping all `akka.*` imports confined to `app/actors/` and `app/streams/` for a low-risk Play 3.0 + Apache Pekko upgrade.

---

## 4. Infrastructure & System Architecture Diagrams

### 4.1 High-Level Infrastructure Topology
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
        FILTERS[Correlation, CORS & Security Headers]
        AUTH[JWT / OIDC Auth & RBAC]
        RL[Redis Lua Rate Limiter]
        CTRL[Modular Sub-Routers & Controllers]
        UPLOAD[UploadController: Direct / Presigned / Multipart]
        POLLER[JobPollerActor + Lease Heartbeat]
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
        LOGS[JSON Logs -> Stdout]
    end

    API & WEB --> LB --> FILTERS --> AUTH --> RL --> CTRL
    WEB <--> KC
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

### 4.2 Mode 1 — Direct Streaming Upload Flow (`<= 100 MiB`)
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as UploadController
    participant Parser as Akka Streams BodyParser
    participant Storage as ObjectStorageService (S3 / Local)
    participant DB as PostgreSQL (file_uploads)

    Client->>API: POST /api/v1/uploads/direct?filename=data.csv (Bearer JWT + Raw Stream)
    API->>Parser: Stream ByteString chunks (O(1) heap, enforce 100 MiB cap, compute SHA-256)
    Parser-->>API: (tempFilePath, bytesWritten, sha256Hex)
    API->>Storage: storeDirectFile(storageKey, contentType, tempFile)
    Note over Storage: S3 Mode: s3Client.putObject(RequestBody.fromFile) + delete tempFile<br/>Local Mode: atomic Files.move(tempFile, targetPath)
    Storage-->>API: StoredFileResult(size, sha256, etag)
    API->>DB: INSERT file_uploads (mode=DIRECT, status=READY)
    API-->>Client: 201 Created {uploadId, status: READY, storageKey, sha256Checksum}
```

### 4.3 Mode 2 — Presigned Single-Part S3 Upload Flow (`10 MiB – 5 GiB`)
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as UploadController
    participant DB as PostgreSQL (file_uploads)
    participant S3 as AWS S3 / MinIO (or Local HMAC)

    Client->>API: POST /api/v1/uploads/presign {filename, contentType, sizeBytes}
    API->>API: Validate RBAC, Redis Rate Limit, Size <= 5 GiB, Allowed MIME
    API->>S3: S3Presigner.presignPutObject(bucket, key, contentType, contentLength, TTL=15m)
    S3-->>API: Presigned PUT URL
    API->>DB: INSERT file_uploads (mode=PRESIGNED_SINGLE, status=PENDING)
    API-->>Client: 201 Created {uploadId, uploadUrl, requiredHeaders, expiresAt}

    Client->>S3: PUT uploadUrl (Raw Binary Stream directly to S3 — 0 bytes through Play!)
    S3-->>Client: 200 OK (ETag header)

    Client->>API: POST /api/v1/uploads/:uploadId/complete {expectedSha256}
    API->>S3: S3Client.headObject(bucket, key)
    S3-->>API: RemoteObjectMetadata(actualSizeBytes, etag)
    API->>DB: UPDATE file_uploads SET status=READY, actual_size_bytes, etag
    API-->>Client: 200 OK {uploadId, status: READY, storageKey, actualSizeBytes}
```

### 4.4 Mode 3 — Presigned Multipart Upload Flow (`100 MiB – 5 TiB`, Parallel & Resumable)
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant API as UploadController
    participant DB as PostgreSQL (file_uploads & parts)
    participant S3 as AWS S3 / MinIO

    Client->>API: POST /api/v1/uploads/multipart/initiate {filename, contentType, totalSizeBytes}
    API->>S3: S3Client.createMultipartUpload(bucket, key, contentType)
    S3-->>API: externalUploadId (S3 UploadId)
    API->>DB: INSERT file_uploads (mode=MULTIPART, status=IN_PROGRESS, external_upload_id)
    API-->>Client: 201 Created {uploadId, externalUploadId, status: IN_PROGRESS}

    par Upload Parts 1..N in Parallel (each >= 5 MiB except last)
        Client->>API: POST /api/v1/uploads/multipart/:id/parts/1/presign
        API->>S3: S3Presigner.presignUploadPart(bucket, key, externalUploadId, partNumber=1)
        API-->>Client: 200 OK {partNumber: 1, uploadUrl}
        Client->>S3: PUT part1_uploadUrl (Chunk 1)
        S3-->>Client: 200 OK (ETag-1)
    and
        Client->>API: POST /api/v1/uploads/multipart/:id/parts/2/presign
        API->>S3: S3Presigner.presignUploadPart(bucket, key, externalUploadId, partNumber=2)
        API-->>Client: 200 OK {partNumber: 2, uploadUrl}
        Client->>S3: PUT part2_uploadUrl (Chunk 2)
        S3-->>Client: 200 OK (ETag-2)
    end

    alt All Parts Succeeded
        Client->>API: POST /api/v1/uploads/multipart/:id/complete {parts: [{1, ETag-1}, {2, ETag-2}]}
        API->>S3: S3Client.completeMultipartUpload(orderedParts) + headObject
        S3-->>API: Final Object ETag & Total Size
        API->>DB: UPDATE file_uploads SET status=READY, actual_size_bytes, etag
        API-->>Client: 200 OK {uploadId, status: READY, storageKey}
    else Client Cancels / Unrecoverable Failure
        Client->>API: POST /api/v1/uploads/multipart/:id/abort
        API->>S3: S3Client.abortMultipartUpload(bucket, key, externalUploadId)
        API->>DB: UPDATE file_uploads SET status=ABORTED
        API-->>Client: 204 No Content
    end
```

### 4.5 Durable Background Job & Akka Streams Pipeline (S3 or Local Input)
```mermaid
flowchart LR
    POLL[JobPollerActor PollTick] -->|FOR UPDATE SKIP LOCKED| DB[(PostgreSQL background_jobs)]
    DB -->|Claimed Job + version N| OPEN[ObjectStorageService.openSource]
    OPEN -->|S3 GetObject / FileIO| FRAME[Framing.delimiter LF]
    FRAME --> KS[UniqueKillSwitch]
    KS --> VAL[Decode & Validate Flow]
    VAL --> BUF[Bounded Buffer Backpressure]
    BUF --> GRP[groupedWithin 500 / 2s]
    GRP --> WRITE[mapAsync 4: Check Cancelled + JDBC Batch Upsert]
    WRITE --> PROG[mapAsync 1: Serialized updateProgress]
    PROG --> DB
    POLL -.->|Lease Heartbeat every 20s| DB
```

### 4.6 Transactional Refresh Token Rotation & Reuse Detection
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant Auth as AuthController
    participant DB as PostgreSQL (refresh_tokens)

    Client->>Auth: POST /api/v1/auth/refresh {refreshToken}
    Auth->>DB: BEGIN TX -> SELECT ... WHERE token_hash = sha256(tok) FOR UPDATE
    alt Token Active & Unexpired
        DB->>DB: INSERT new refresh_token (same family_id)
        DB->>DB: UPDATE old token SET revoked_at=NOW(), replaced_by=new_id
        DB-->>Auth: COMMIT -> Rotated(user, roles, perms)
        Auth-->>Client: 200 OK {newAccessToken, newRefreshToken}
    else Token Already Revoked / Replaced (THEFT / REUSE!)
        DB->>DB: UPDATE refresh_tokens SET revoked_at=NOW() WHERE family_id = tok.family_id
        DB-->>Auth: COMMIT (Do NOT rollback!) -> TokenReuseDetected
        Auth-->>Client: 401 Unauthorized (Entire token family revoked)
    end
```
