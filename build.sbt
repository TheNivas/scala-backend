lazy val jacksonVersion = "2.15.2"
lazy val akkaVersion    = "2.6.21"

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
      // Keep Play, Akka serialization and Logback on the same Jackson release.
      "com.fasterxml.jackson.core"       % "jackson-annotations"            % jacksonVersion,
      "com.fasterxml.jackson.core"       % "jackson-core"                   % jacksonVersion,
      "com.fasterxml.jackson.core"       % "jackson-databind"               % jacksonVersion,
      "com.fasterxml.jackson.dataformat" % "jackson-dataformat-cbor"        % jacksonVersion,
      "com.fasterxml.jackson.datatype"   % "jackson-datatype-jdk8"          % jacksonVersion,
      "com.fasterxml.jackson.datatype"   % "jackson-datatype-jsr310"        % jacksonVersion,
      "com.fasterxml.jackson.module"     % "jackson-module-parameter-names" % jacksonVersion,
      "com.fasterxml.jackson.module"    %% "jackson-module-scala"           % jacksonVersion,
      // Keep Akka runtime and test kits aligned with Play.
      "com.typesafe.akka"      %% "akka-actor"               % akkaVersion,
      "com.typesafe.akka"      %% "akka-stream"              % akkaVersion,
      "com.typesafe.akka"      %% "akka-slf4j"               % akkaVersion,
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
      "com.typesafe.akka"      %% "akka-testkit"             % akkaVersion % Test,
      "com.typesafe.akka"      %% "akka-stream-testkit"      % akkaVersion % Test,
      "org.mockito"            %% "mockito-scala"            % "1.17.37"% Test,
      "org.testcontainers"      % "postgresql"               % "1.20.4" % Test,
      "org.testcontainers"      % "testcontainers"           % "1.20.4" % Test
    ),
    Test / parallelExecution := false
  )
