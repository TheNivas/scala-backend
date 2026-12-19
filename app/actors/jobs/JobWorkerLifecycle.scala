package com.platform.actors.jobs

import akka.actor.{ActorRef, ActorSystem}
import com.platform.infrastructure.storage.ObjectStorageService
import com.platform.observability.MetricsRegistry
import com.platform.repositories.contracts.JobRepository
import com.platform.streams.JobStreamPipeline
import play.api.Configuration
import play.api.inject.ApplicationLifecycle

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class JobWorkerLifecycle @Inject() (
    system: ActorSystem,
    config: Configuration,
    jobRepository: JobRepository,
    storageService: ObjectStorageService,
    pipeline: JobStreamPipeline,
    metrics: MetricsRegistry,
    lifecycle: ApplicationLifecycle
)(implicit ec: ExecutionContext) {

  private val poller: ActorRef = system.actorOf(
    JobPollerActor.props(
      workerId = config.get[String]("platform.jobs.workerId"),
      leaseDurationSeconds = config.get[Int]("platform.jobs.leaseDurationSeconds"),
      heartbeatIntervalSeconds = config.get[Int]("platform.jobs.heartbeatIntervalSeconds"),
      maxConcurrentJobs = config.get[Int]("platform.jobs.maxConcurrentJobs"),
      batchSize = config.get[Int]("platform.jobs.batchSize"),
      parallelism = config.get[Int]("platform.jobs.parallelism"),
      jobRepository = jobRepository,
      storageService = storageService,
      pipeline = pipeline,
      metrics = metrics
    ),
    name = "job-poller-actor"
  )

  lifecycle.addStopHook { () =>
    Future.successful {
      poller ! JobPollerActor.StopPolling
    }
  }
}
