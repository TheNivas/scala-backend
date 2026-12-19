package com.platform.modules

import com.google.inject.AbstractModule
import com.platform.actors.jobs.JobWorkerLifecycle
import com.platform.actors.supervisors.JobSupervisionActor
import com.platform.infrastructure.storage.{
  LocalPresignedStorageService,
  ObjectStorageService,
  S3PresignedStorageService
}
import com.platform.repositories.contracts.{JobRepository, UploadRepository, UserRepository}
import com.platform.repositories.slick.{
  SlickJobRepository,
  SlickUploadRepository,
  SlickUserRepository
}
import play.api.libs.concurrent.AkkaGuiceSupport
import play.api.{Configuration, Environment}

class PlatformModule(environment: Environment, configuration: Configuration)
    extends AbstractModule
    with AkkaGuiceSupport {

  override def configure(): Unit = {
    bind(classOf[UserRepository]).to(classOf[SlickUserRepository])
    bind(classOf[JobRepository]).to(classOf[SlickJobRepository])
    bind(classOf[UploadRepository]).to(classOf[SlickUploadRepository])
    bind(classOf[JobWorkerLifecycle]).asEagerSingleton()

    // Supervision Actor sitting between JobController and SlickJobRepository
    bindActor[JobSupervisionActor]("job-supervision-actor")

    val storageProvider =
      configuration.getOptional[String]("platform.storage.provider").getOrElse("local")
    storageProvider.toLowerCase match {
      case "s3"    => bind(classOf[ObjectStorageService]).to(classOf[S3PresignedStorageService])
      case "local" => bind(classOf[ObjectStorageService]).to(classOf[LocalPresignedStorageService])
      case other =>
        throw new IllegalArgumentException(s"Unsupported platform.storage.provider: $other")
    }
  }
}
