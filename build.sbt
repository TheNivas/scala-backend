name         := "scala-backend-platform"
organization := "com.platform"
version      := "1.2.0"

lazy val root = (project in file("."))
  .enablePlugins(PlayScala)
  .settings(
    scalaVersion := "2.13.18",
    scalacOptions ++= Seq(
      "-deprecation",
      "-feature",
      "-unchecked",
      "-Wunused:imports",
      "-Wunused:locals"
    ),
    libraryDependencies ++= Seq(
      guice,
      ws,
      // Database & Slick
      "com.typesafe.play"      %% "play-slick"               % "5.4.0",
      "com.typesafe.play"      %% "play-slick-evolutions"    % "5.4.0",
      "org.postgresql"          % "postgresql"               % "42.7.5",
      "com.zaxxer"              % "HikariCP"                 % "5.1.0",
      // Akka 2.6.20 baseline (Apache 2.0, isolated for future Apache Pekko migration)
      "com.typesafe.akka"      %% "akka-actor"               % "2.6.20",
      "com.typesafe.akka"      %% "akka-stream"              % "2.6.20",
      "com.typesafe.akka"      %% "akka-slf4j"               % "2.6.20",
      // Redis (Lettuce async)
      "io.lettuce"              % "lettuce-core"             % "6.5.2.RELEASE",
      // AWS S3 SDK v2 (Presigned PUT, Direct PutObject, Multipart Upload, HeadObject, GetObject)
      "software.amazon.awssdk"  % "s3"                       % "2.61.1",
      // Security: JWT & BCrypt
      "com.nimbusds"            % "nimbus-jose-jwt"          % "9.47",
      "org.mindrot"             % "jbcrypt"                  % "0.4",
      // Observability: Prometheus & Structured Logging
      "io.prometheus"           % "simpleclient"             % "0.16.0",
      "io.prometheus"           % "simpleclient_hotspot"     % "0.16.0",
      "io.prometheus"           % "simpleclient_common"      % "0.16.0",
      "net.logstash.logback"    % "logstash-logback-encoder" % "7.4",
      // Testing
      "org.scalatestplus.play" %% "scalatestplus-play"       % "7.0.1"  % Test,
      "com.typesafe.akka"      %% "akka-testkit"             % "2.6.20" % Test,
      "com.typesafe.akka"      %% "akka-stream-testkit"      % "2.6.20" % Test,
      "org.mockito"            %% "mockito-scala"            % "1.17.37"% Test,
      "org.testcontainers"      % "postgresql"               % "1.20.4" % Test,
      "org.testcontainers"      % "testcontainers"           % "1.20.4" % Test
    ),
    Test / parallelExecution := false
  )
