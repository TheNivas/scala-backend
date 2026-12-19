# syntax=docker/dockerfile:1.7
FROM sbtscala/scala-sbt:eclipse-temurin-21.0.4_7_1.10.7_2.13.16 AS builder
WORKDIR /build
COPY project/ project/
COPY build.sbt .
RUN sbt update
COPY app/ app/
COPY conf/ conf/
RUN sbt stage

FROM eclipse-temurin:21-jre-jammy AS runtime
RUN groupadd -r platform && useradd -r -g platform platform
WORKDIR /opt/platform
COPY --from=builder --chown=platform:platform /build/target/universal/stage/ /opt/platform/
USER platform
EXPOSE 9000
HEALTHCHECK --interval=15s --timeout=3s --start-period=20s --retries=3 \
  CMD curl -fsS http://localhost:9000/health || exit 1
ENTRYPOINT ["/opt/platform/bin/scala-backend-platform"]
CMD ["-J-XX:+UseContainerSupport", "-J-XX:MaxRAMPercentage=75.0", "-Dhttp.port=9000"]
