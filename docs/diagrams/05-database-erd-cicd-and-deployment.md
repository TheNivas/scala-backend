# Database ERD, CI/CD & Deployment Diagrams

## PostgreSQL Entity-Relationship Diagram
```mermaid
erDiagram
    USERS ||--o{ USER_ROLES : has
    ROLES ||--o{ USER_ROLES : assigned_to
    ROLES ||--o{ ROLE_PERMISSIONS : grants
    PERMISSIONS ||--o{ ROLE_PERMISSIONS : granted_by
    USERS ||--o{ REFRESH_TOKENS : owns
    USERS ||--o{ BROWSER_SESSIONS : owns
    USERS ||--o{ AUDIT_LOGS : triggers
    USERS ||--o{ FILE_UPLOADS : uploads
    FILE_UPLOADS ||--o{ FILE_UPLOAD_PARTS : contains
    USERS ||--o{ BACKGROUND_JOBS : submits
    BACKGROUND_JOBS ||--o{ JOB_ATTEMPTS : tracks
    BACKGROUND_JOBS ||--o{ JOB_ERRORS : records
    BACKGROUND_JOBS ||--o{ IMPORTED_RECORDS : writes
```

## GitHub Actions CI/CD Pipeline
```mermaid
flowchart LR
    PR[Pull Request / Push] --> FMT[scalafmtCheckAll]
    FMT --> COMP[sbt clean compile Test/compile]
    COMP --> TEST[sbt test + Testcontainers]
    TEST --> SEC[Trivy FS Vulnerability Scan]
    SEC --> DOCK[Docker Multi-Stage Build]
    DOCK -->|Git Tag v*.*.*| REL[sbt dist + Release Image]
```

## Kubernetes Target Deployment Topology
```mermaid
flowchart TB
    ING[Ingress / TLS Termination] --> SVC[ClusterIP Service :9000]
    SVC --> POD1[App Pod 1: Liveness /health, Readiness /ready]
    SVC --> POD2[App Pod 2: Liveness /health, Readiness /ready]
    MIG[Pre-Rollout Migration Job: Play Evolutions] --> PG[(Managed PostgreSQL 16)]
    POD1 & POD2 --> PG
    POD1 & POD2 --> REDIS[(Managed Redis 7)]
    POD1 & POD2 --> S3[(AWS S3 Bucket)]
    HPA[HorizontalPodAutoscaler] -.-> POD1 & POD2
```
