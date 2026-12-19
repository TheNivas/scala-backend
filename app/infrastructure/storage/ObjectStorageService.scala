package com.platform.infrastructure.storage

import akka.stream.IOResult
import akka.stream.scaladsl.{FileIO, Source, StreamConverters}
import akka.util.ByteString
import com.platform.domain.uploads.{
  CompletedPartInput,
  PresignedPartTicket,
  PresignedUploadTicket,
  StoredFileResult
}
import com.platform.errors.AppError
import com.platform.infrastructure.execution.BlockingExecutionContext
import play.api.Configuration
import play.api.inject.ApplicationLifecycle
import software.amazon.awssdk.auth.credentials.{
  AwsBasicCredentials,
  DefaultCredentialsProvider,
  StaticCredentialsProvider
}
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.{S3Client, S3Configuration}
import software.amazon.awssdk.services.s3.model._
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.{
  PutObjectPresignRequest,
  UploadPartPresignRequest
}

import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths, StandardOpenOption}
import java.security.MessageDigest
import java.time.{Duration => JavaDuration, Instant}
import java.util.{Base64, UUID}
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal

final case class RemoteObjectMetadata(sizeBytes: Long, etag: String)

/** Storage Port supporting all 3 upload patterns across Local Disk and AWS S3 (or MinIO):
  *   1. Presigned Single-Part Upload (PUT) 2. Direct Server Streaming Upload (POST ->
  *      storeDirectFile) 3. Multipart Upload (Initiate -> PresignPart -> Complete / Abort) 4.
  *      Streaming Read (`openSource`) for Akka Streams JobPollerActor
  */
trait ObjectStorageService {
  def providerName: String

  def buildStorageKey(ownerId: UUID, uploadId: UUID): String =
    s"uploads/${ownerId.toString}/${uploadId.toString}.bin"

  // --- Mode 1: Presigned Single-Part ---
  def generatePresignedUpload(
      uploadId: UUID,
      ownerId: UUID,
      contentType: String,
      maxBytes: Long,
      now: Instant = Instant.now()
  ): Future[PresignedUploadTicket]

  def verifyPresignedSignature(
      uploadId: UUID,
      contentType: String,
      maxBytes: Long,
      expiresEpochSec: Long,
      signature: String,
      now: Instant = Instant.now()
  ): Either[AppError, Unit]

  def verifyRemoteObject(storageKey: String): Future[Either[AppError, RemoteObjectMetadata]]

  // --- Mode 2: Direct Upload (persisting a temp-streamed file into storage) ---
  def storeDirectFile(
      storageKey: String,
      contentType: String,
      tempFile: Path,
      actualSizeBytes: Long,
      sha256Hex: String
  ): Future[StoredFileResult]

  // --- Mode 3: Multipart Upload ---
  def initiateMultipartUpload(storageKey: String, contentType: String): Future[String]

  def generatePresignedPartUrl(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      partNumber: Int,
      now: Instant = Instant.now()
  ): Future[PresignedPartTicket]

  def verifyPartSignature(
      uploadId: UUID,
      partNumber: Int,
      expiresEpochSec: Long,
      signature: String,
      now: Instant = Instant.now()
  ): Either[AppError, Unit]

  def completeMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      parts: Seq[CompletedPartInput]
  ): Future[Either[AppError, StoredFileResult]]

  def abortMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String
  ): Future[Unit]

  // --- Local Path Helpers & Job Streaming Read ---
  def resolveLocalPath(storageKey: String): Either[AppError, Path]
  def resolveLocalPartPath(uploadId: UUID, partNumber: Int): Either[AppError, Path]
  def openSource(storageKey: String): Either[AppError, Source[ByteString, Future[IOResult]]]
}

@Singleton
class LocalPresignedStorageService @Inject() (
    config: Configuration,
    blockingEc: BlockingExecutionContext
) extends ObjectStorageService {

  override val providerName: String = "local"

  private val baseDir =
    Paths.get(config.get[String]("platform.storage.local.baseDir")).toAbsolutePath.normalize()
  private val publicBaseUrl =
    config.get[String]("platform.storage.local.publicBaseUrl").stripSuffix("/")
  private val signingSecret =
    config.get[String]("platform.storage.presignSecret").getBytes(StandardCharsets.UTF_8)
  private val urlTtlSeconds = config.get[Long]("platform.storage.presignTtlSeconds")

  require(signingSecret.length >= 32, "platform.storage.presignSecret must be at least 32 bytes")

  override def generatePresignedUpload(
      uploadId: UUID,
      ownerId: UUID,
      contentType: String,
      maxBytes: Long,
      now: Instant
  ): Future[PresignedUploadTicket] = {
    val expiresAt       = now.plusSeconds(urlTtlSeconds)
    val expiresEpochSec = expiresAt.getEpochSecond
    val storageKey      = buildStorageKey(ownerId, uploadId)
    val sig = signCanonical(s"PUT\n${uploadId.toString}\n$contentType\n$maxBytes\n$expiresEpochSec")
    val uploadUrl =
      s"$publicBaseUrl/api/v1/uploads/${uploadId.toString}/content?expires=$expiresEpochSec&sig=$sig"

    Future.successful(
      PresignedUploadTicket(
        uploadId = uploadId,
        storageProvider = providerName,
        storageKey = storageKey,
        uploadUrl = uploadUrl,
        httpMethod = "PUT",
        requiredHeaders = Map("Content-Type" -> contentType),
        maxBytes = maxBytes,
        expiresAt = expiresAt
      )
    )
  }

  override def verifyPresignedSignature(
      uploadId: UUID,
      contentType: String,
      maxBytes: Long,
      expiresEpochSec: Long,
      signature: String,
      now: Instant
  ): Either[AppError, Unit] =
    if (now.getEpochSecond > expiresEpochSec)
      Left(AppError.Unauthorized("Presigned upload URL has expired"))
    else {
      val expected = signCanonical(
        s"PUT\n${uploadId.toString}\n$contentType\n$maxBytes\n$expiresEpochSec"
      )
      val ok = MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.UTF_8),
        signature.getBytes(StandardCharsets.UTF_8)
      )
      Either.cond(ok, (), AppError.Unauthorized("Invalid presigned upload signature"))
    }

  override def verifyRemoteObject(
      storageKey: String
  ): Future[Either[AppError, RemoteObjectMetadata]] =
    Future {
      resolveLocalPath(storageKey).flatMap { p =>
        if (Files.exists(p)) Right(RemoteObjectMetadata(Files.size(p), s"local-${Files.size(p)}"))
        else Left(AppError.NotFound("Uploaded object not found on local storage"))
      }
    }(blockingEc)

  override def storeDirectFile(
      storageKey: String,
      contentType: String,
      tempFile: Path,
      actualSizeBytes: Long,
      sha256Hex: String
  ): Future[StoredFileResult] =
    Future {
      resolveLocalPath(storageKey) match {
        case Left(err) => throw new IllegalArgumentException(err.detail)
        case Right(targetPath) =>
          Files.move(tempFile, targetPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
          StoredFileResult(actualSizeBytes, sha256Hex, s""""$sha256Hex"""")
      }
    }(blockingEc)

  override def initiateMultipartUpload(storageKey: String, contentType: String): Future[String] =
    Future.successful(s"local-mpu-${UUID.randomUUID().toString}")

  override def generatePresignedPartUrl(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      partNumber: Int,
      now: Instant
  ): Future[PresignedPartTicket] = {
    val expiresAt = now.plusSeconds(urlTtlSeconds)
    val expSec    = expiresAt.getEpochSecond
    val sig       = signCanonical(s"PUT_PART\n${uploadId.toString}\n$partNumber\n$expSec")
    val url =
      s"$publicBaseUrl/api/v1/uploads/multipart/${uploadId.toString}/parts/$partNumber?expires=$expSec&sig=$sig"
    Future.successful(PresignedPartTicket(uploadId, partNumber, url, "PUT", expiresAt))
  }

  override def verifyPartSignature(
      uploadId: UUID,
      partNumber: Int,
      expiresEpochSec: Long,
      signature: String,
      now: Instant
  ): Either[AppError, Unit] =
    if (now.getEpochSecond > expiresEpochSec)
      Left(AppError.Unauthorized("Presigned part URL has expired"))
    else {
      val expected = signCanonical(s"PUT_PART\n${uploadId.toString}\n$partNumber\n$expiresEpochSec")
      val ok = MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.UTF_8),
        signature.getBytes(StandardCharsets.UTF_8)
      )
      Either.cond(ok, (), AppError.Unauthorized("Invalid presigned part signature"))
    }

  /** Assembles local parts sequentially using bounded 64KB buffer (O(1) heap), computing final
    * SHA-256.
    */
  override def completeMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      parts: Seq[CompletedPartInput]
  ): Future[Either[AppError, StoredFileResult]] =
    Future {
      resolveLocalPath(storageKey).flatMap { targetPath =>
        val ordered = parts.sortBy(_.partNumber)
        val digest  = MessageDigest.getInstance("SHA-256")
        val buffer  = new Array[Byte](65536)
        var total   = 0L

        val out = Files.newOutputStream(
          targetPath,
          StandardOpenOption.CREATE,
          StandardOpenOption.TRUNCATE_EXISTING
        )
        try
          ordered.foreach { p =>
            val partPath = resolveLocalPartPath(uploadId, p.partNumber).getOrElse(
              throw new IllegalStateException("Invalid part path")
            )
            if (!Files.exists(partPath))
              throw new IllegalArgumentException(s"Missing uploaded part ${p.partNumber}")
            val in = Files.newInputStream(partPath)
            try {
              var n = in.read(buffer)
              while (n != -1) {
                out.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                total += n
                n = in.read(buffer)
              }
            } finally in.close()
          }
        finally out.close()

        // Cleanup part files after successful assembly
        ordered.foreach(p =>
          resolveLocalPartPath(uploadId, p.partNumber).foreach(Files.deleteIfExists)
        )
        val hex = digest.digest().map("%02x".format(_)).mkString
        Right(StoredFileResult(total, hex, s""""$hex-${ordered.size}""""))
      }
    }(blockingEc)

  override def abortMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String
  ): Future[Unit] =
    Future {
      val partDir = baseDir.resolve(s"parts/${uploadId.toString}").normalize()
      if (partDir.startsWith(baseDir) && Files.exists(partDir)) {
        Files.walk(partDir).iterator().asScala.toSeq.reverse.foreach(Files.deleteIfExists)
      }
    }(blockingEc)

  override def resolveLocalPath(storageKey: String): Either[AppError, Path] = {
    val resolved = baseDir.resolve(storageKey).normalize()
    if (!resolved.startsWith(baseDir))
      Left(AppError.ValidationError("Invalid storage key path traversal detected"))
    else {
      Files.createDirectories(resolved.getParent)
      Right(resolved)
    }
  }

  override def resolveLocalPartPath(uploadId: UUID, partNumber: Int): Either[AppError, Path] =
    resolveLocalPath(s"parts/${uploadId.toString}/part-$partNumber.bin")

  override def openSource(
      storageKey: String
  ): Either[AppError, Source[ByteString, Future[IOResult]]] =
    resolveLocalPath(storageKey).map(p => FileIO.fromPath(p))

  private def signCanonical(canonical: String): String = {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(new SecretKeySpec(signingSecret, "HmacSHA256"))
    Base64.getUrlEncoder
      .withoutPadding()
      .encodeToString(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)))
  }
}

/** Production AWS S3 / MinIO implementation using AWS SDK for Java v2 (2.61.1). Supports Presigned
  * Single-Part PUT, Direct PutObject, Native S3 Multipart Upload, HeadObject verification, and
  * streaming GetObject for Akka Streams job workers.
  */
@Singleton
class S3PresignedStorageService @Inject() (
    config: Configuration,
    blockingEc: BlockingExecutionContext,
    lifecycle: ApplicationLifecycle
)(implicit ec: ExecutionContext)
    extends ObjectStorageService {

  override val providerName: String = "s3"

  private val bucket = config.get[String]("platform.storage.s3.bucket")
  private val region = Region.of(config.get[String]("platform.storage.s3.region"))
  private val endpointOverride =
    config.getOptional[String]("platform.storage.s3.endpointOverride").filter(_.nonEmpty)
  private val forcePathStyle = config.get[Boolean]("platform.storage.s3.forcePathStyle")
  private val accessKeyId =
    config.getOptional[String]("platform.storage.s3.accessKeyId").filter(_.nonEmpty)
  private val secretAccessKey =
    config.getOptional[String]("platform.storage.s3.secretAccessKey").filter(_.nonEmpty)
  private val urlTtlSeconds = config.get[Long]("platform.storage.presignTtlSeconds")

  private val credentialsProvider = (accessKeyId, secretAccessKey) match {
    case (Some(ak), Some(sk)) =>
      StaticCredentialsProvider.create(AwsBasicCredentials.create(ak, sk))
    case _ => DefaultCredentialsProvider.create()
  }

  private lazy val s3Client: S3Client = {
    val b = S3Client
      .builder()
      .region(region)
      .credentialsProvider(credentialsProvider)
      .serviceConfiguration(
        S3Configuration.builder().pathStyleAccessEnabled(forcePathStyle).build()
      )
    endpointOverride.foreach(ep => b.endpointOverride(URI.create(ep)))
    b.build()
  }

  private lazy val s3Presigner: S3Presigner = {
    val b = S3Presigner
      .builder()
      .region(region)
      .credentialsProvider(credentialsProvider)
      .serviceConfiguration(
        S3Configuration.builder().pathStyleAccessEnabled(forcePathStyle).build()
      )
    endpointOverride.foreach(ep => b.endpointOverride(URI.create(ep)))
    b.build()
  }

  lifecycle.addStopHook { () =>
    Future {
      try s3Presigner.close()
      catch { case NonFatal(_) => () }
      try s3Client.close()
      catch { case NonFatal(_) => () }
    }(blockingEc)
  }

  override def generatePresignedUpload(
      uploadId: UUID,
      ownerId: UUID,
      contentType: String,
      maxBytes: Long,
      now: Instant
  ): Future[PresignedUploadTicket] =
    Future {
      val storageKey = buildStorageKey(ownerId, uploadId)
      val putReq = PutObjectRequest
        .builder()
        .bucket(bucket)
        .key(storageKey)
        .contentType(contentType)
        .contentLength(maxBytes)
        .build()

      val presignReq = PutObjectPresignRequest
        .builder()
        .signatureDuration(JavaDuration.ofSeconds(urlTtlSeconds))
        .putObjectRequest(putReq)
        .build()

      val presigned = s3Presigner.presignPutObject(presignReq)
      PresignedUploadTicket(
        uploadId = uploadId,
        storageProvider = providerName,
        storageKey = storageKey,
        uploadUrl = presigned.url().toString,
        httpMethod = "PUT",
        requiredHeaders = Map("Content-Type" -> contentType),
        maxBytes = maxBytes,
        expiresAt = presigned.expiration()
      )
    }(blockingEc)

  override def verifyPresignedSignature(
      uploadId: UUID,
      contentType: String,
      maxBytes: Long,
      expiresEpochSec: Long,
      signature: String,
      now: Instant
  ): Either[AppError, Unit] =
    Left(
      AppError.ValidationError(
        "Local upload endpoint is disabled when S3 provider is active; upload directly to S3 presigned URL"
      )
    )

  override def verifyRemoteObject(
      storageKey: String
  ): Future[Either[AppError, RemoteObjectMetadata]] =
    Future {
      try {
        val resp =
          s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(storageKey).build())
        Right(RemoteObjectMetadata(resp.contentLength(), resp.eTag()))
      } catch {
        case _: NoSuchKeyException => Left(AppError.NotFound("Object not found in S3 bucket"))
        case NonFatal(ex) =>
          Left(AppError.ServiceUnavailable(s"S3 HeadObject failed: ${ex.getMessage}"))
      }
    }(blockingEc)

  override def storeDirectFile(
      storageKey: String,
      contentType: String,
      tempFile: Path,
      actualSizeBytes: Long,
      sha256Hex: String
  ): Future[StoredFileResult] =
    Future {
      try {
        val req = PutObjectRequest
          .builder()
          .bucket(bucket)
          .key(storageKey)
          .contentType(contentType)
          .contentLength(actualSizeBytes)
          .metadata(Map("sha256" -> sha256Hex).asJava)
          .build()
        val resp = s3Client.putObject(req, RequestBody.fromFile(tempFile))
        StoredFileResult(actualSizeBytes, sha256Hex, resp.eTag())
      } finally
        Files.deleteIfExists(tempFile)
    }(blockingEc)

  override def initiateMultipartUpload(storageKey: String, contentType: String): Future[String] =
    Future {
      val req = CreateMultipartUploadRequest
        .builder()
        .bucket(bucket)
        .key(storageKey)
        .contentType(contentType)
        .build()
      s3Client.createMultipartUpload(req).uploadId()
    }(blockingEc)

  override def generatePresignedPartUrl(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      partNumber: Int,
      now: Instant
  ): Future[PresignedPartTicket] =
    Future {
      val partReq = UploadPartRequest
        .builder()
        .bucket(bucket)
        .key(storageKey)
        .uploadId(externalUploadId)
        .partNumber(partNumber)
        .build()

      val presignReq = UploadPartPresignRequest
        .builder()
        .signatureDuration(JavaDuration.ofSeconds(urlTtlSeconds))
        .uploadPartRequest(partReq)
        .build()

      val presigned = s3Presigner.presignUploadPart(presignReq)
      PresignedPartTicket(
        uploadId,
        partNumber,
        presigned.url().toString,
        "PUT",
        presigned.expiration()
      )
    }(blockingEc)

  override def verifyPartSignature(
      uploadId: UUID,
      partNumber: Int,
      expiresEpochSec: Long,
      signature: String,
      now: Instant
  ): Either[AppError, Unit] =
    Left(AppError.ValidationError("Upload parts directly to the S3 presigned part URL"))

  override def completeMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String,
      parts: Seq[CompletedPartInput]
  ): Future[Either[AppError, StoredFileResult]] =
    Future {
      try {
        val completedParts = parts
          .sortBy(_.partNumber)
          .map(p => CompletedPart.builder().partNumber(p.partNumber).eTag(p.etag).build())
          .asJava

        val req = CompleteMultipartUploadRequest
          .builder()
          .bucket(bucket)
          .key(storageKey)
          .uploadId(externalUploadId)
          .multipartUpload(CompletedMultipartUpload.builder().parts(completedParts).build())
          .build()

        val resp = s3Client.completeMultipartUpload(req)
        val head =
          s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(storageKey).build())
        Right(StoredFileResult(head.contentLength(), "", resp.eTag()))
      } catch {
        case NonFatal(ex) =>
          Left(AppError.ValidationError(s"S3 CompleteMultipartUpload failed: ${ex.getMessage}"))
      }
    }(blockingEc)

  override def abortMultipartUpload(
      uploadId: UUID,
      storageKey: String,
      externalUploadId: String
  ): Future[Unit] =
    Future {
      val req = AbortMultipartUploadRequest
        .builder()
        .bucket(bucket)
        .key(storageKey)
        .uploadId(externalUploadId)
        .build()
      s3Client.abortMultipartUpload(req)
      ()
    }(blockingEc)

  override def resolveLocalPath(storageKey: String): Either[AppError, Path] =
    Left(AppError.ValidationError("Local path resolution is not applicable for S3 provider"))

  override def resolveLocalPartPath(uploadId: UUID, partNumber: Int): Either[AppError, Path] =
    Left(AppError.ValidationError("Local part path resolution is not applicable for S3 provider"))

  override def openSource(
      storageKey: String
  ): Either[AppError, Source[ByteString, Future[IOResult]]] = {
    val src = StreamConverters.fromInputStream(() =>
      s3Client.getObject(GetObjectRequest.builder().bucket(bucket).key(storageKey).build())
    )
    Right(src)
  }
}
