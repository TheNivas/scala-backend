# syntax=docker/dockerfile:1.7
FROM eclipse-temurin:25-jdk AS builder
WORKDIR /build
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates gnupg \
  && echo "deb https://repo.scala-sbt.org/scalasbt/debian /" | tee /etc/apt/sources.list.d/sbt.list \
  && curl -fsSL "https://keyserver.ubuntu.com/pks/lookup?op=get&search=0x2EE0EA64E40A89B84B2DF73499E82A75642AC823" | gpg --dearmor -o /etc/apt/trusted.gpg.d/sbt.gpg \
  && apt-get update && apt-get install -y --no-install-recommends sbt \
  && rm -rf /var/lib/apt/lists/*
COPY project/ project/
COPY build.sbt .
RUN sbt update
COPY app/ app/
COPY conf/ conf/
RUN sbt stage

FROM eclipse-temurin:25-jre AS runtime
RUN groupadd -r platform && useradd -r -g platform platform
WORKDIR /opt/platform
COPY --from=builder --chown=platform:platform /build/target/universal/stage/ /opt/platform/
USER platform
EXPOSE 9000
HEALTHCHECK --interval=15s --timeout=3s --start-period=20s --retries=3 \
  CMD curl -fsS http://localhost:9000/health || exit 1
ENTRYPOINT ["/opt/platform/bin/scala-backend-platform"]
CMD ["-J-XX:+UseContainerSupport", "-J-XX:MaxRAMPercentage=75.0", "-Dhttp.port=9000"]
