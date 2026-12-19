# Large File Upload Architecture (Direct, Presigned & Multipart)

All three upload modes share a single `ObjectStorageService` port and `file_uploads` / `file_upload_parts` schema (`3.sql`):

1. **Direct Streaming (`POST /api/v1/uploads/direct`):** Best for `<= 100 MiB`. Streams through Play with `O(1)` heap, computes SHA-256 on the fly, and persists to Local or S3 `PutObject`.
2. **Presigned Single-Part (`POST /api/v1/uploads/presign`):** Best for `10 MiB – 5 GiB`. Client uploads directly to S3 `S3Presigner` URL (or Local HMAC URL), then calls `POST /:id/complete` which verifies via S3 `HeadObject`.
3. **Presigned Multipart (`POST /api/v1/uploads/multipart/*`):** Best for `100 MiB – 5 TiB`. Supports up to 10,000 parallel resumable chunks with `initiate`, per-part `presign`, `complete`, and `abort`.

See sequence diagrams in `docs/diagrams/03-upload-flows-direct-presigned-multipart.md`.
