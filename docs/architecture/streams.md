# Akka Streams & Persistent Background Jobs

- **Source Abstraction:** `ObjectStorageService.openSource(storageKey)` streams bytes directly from Local Disk (`FileIO.fromPath`) or AWS S3 (`StreamConverters.fromInputStream` over `GetObject`) with `O(1)` heap memory.
- **Pipeline Stages (`JobStreamPipeline`):**
  1. `Framing.delimiter("\n", maximumFrameLength = 65536)` — protects heap against unbounded single-line payloads.
  2. `KillSwitches.single` — supports immediate stream abortion on cancellation or lease loss.
  3. `decodeAndValidate` — splits CSV into `Either[JobErrorRecord, ValidatedRecord]` using Play `Json.obj` for safe JSON escaping.
  4. `buffer(batchSize * 2, OverflowStrategy.backpressure)` + `groupedWithin(batchSize, 2.seconds)`.
  5. `parallelBatchWrite` (`mapAsync(parallelism)`) — checks durable cancellation, executes JDBC batch upsert (`insertImportedBatch`), and batch-inserts errors (`insertJobErrors`).
  6. `persistProgress` (`mapAsync(1)`) — serializes `updateProgress` updates on the shared `background_jobs` row, eliminating PostgreSQL row-lock contention while preserving fencing `version` checks.
  7. `Sink.fold(BatchOutcome)` — aggregates final batch totals.
