# File Upload Flows (Direct, Presigned Single-Part & Multipart)

## Mode 1: Direct Streaming Upload (`<= 100 MiB`)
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
    Note over Storage: S3: s3Client.putObject(RequestBody.fromFile) + delete tempFile<br/>Local: atomic Files.move(tempFile, targetPath)
    Storage-->>API: StoredFileResult(size, sha256, etag)
    API->>DB: INSERT file_uploads (mode=DIRECT, status=READY)
    API-->>Client: 201 Created {uploadId, status: READY, storageKey, sha256Checksum}
```

## Mode 2: Presigned Single-Part Upload (`10 MiB – 5 GiB`)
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

## Mode 3: Presigned Multipart Upload (`100 MiB – 5 TiB`, Parallel & Resumable)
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

    par Parallel Chunk Uploads (Parts 1..N, >= 5 MiB each except last)
        Client->>API: POST /api/v1/uploads/multipart/:id/parts/1/presign
        API->>S3: S3Presigner.presignUploadPart(bucket, key, externalUploadId, partNumber=1)
        API-->>Client: 200 OK {partNumber: 1, uploadUrl}
        Client->>S3: PUT part1_uploadUrl
        S3-->>Client: 200 OK (ETag-1)
    and
        Client->>API: POST /api/v1/uploads/multipart/:id/parts/2/presign
        API->>S3: S3Presigner.presignUploadPart(bucket, key, externalUploadId, partNumber=2)
        API-->>Client: 200 OK {partNumber: 2, uploadUrl}
        Client->>S3: PUT part2_uploadUrl
        S3-->>Client: 200 OK (ETag-2)
    end

    alt All Parts Uploaded
        Client->>API: POST /api/v1/uploads/multipart/:id/complete {parts: [{1, ETag-1}, {2, ETag-2}]}
        API->>S3: S3Client.completeMultipartUpload(orderedParts) + headObject
        S3-->>API: Final Object ETag & Total Size
        API->>DB: UPDATE file_uploads SET status=READY, actual_size_bytes, etag
        API-->>Client: 200 OK {uploadId, status: READY, storageKey}
    else Abort / Failure
        Client->>API: POST /api/v1/uploads/multipart/:id/abort
        API->>S3: S3Client.abortMultipartUpload(bucket, key, externalUploadId)
        API->>DB: UPDATE file_uploads SET status=ABORTED
        API-->>Client: 204 No Content
    end
```
