# syntax=docker/dockerfile:1

FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS builder
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle ./gradle
RUN chmod +x gradlew && ./gradlew --no-daemon dependencies || true
COPY src ./src
RUN ./gradlew --no-daemon bootJar && \
    find build/libs -maxdepth 1 -name 'core-*.jar' ! -name '*-plain.jar' -exec cp {} /tmp/flowloom-core.jar \;

FROM eclipse-temurin:25-jre
LABEL org.opencontainers.image.title="Flowloom Core" \
      org.opencontainers.image.description="Flowloom Core Control Plane API & WebSocket Server" \
      org.opencontainers.image.source="https://github.com/HualiNox/Flowloom"

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl ca-certificates tzdata && \
    rm -rf /var/lib/apt/lists/* && \
    mkdir -p /app /data

WORKDIR /app
COPY --from=builder /tmp/flowloom-core.jar /app/flowloom-core.jar

ENV FLOWLOOM_LAUNCH_HOME=/data \
    SERVER_PORT=8080 \
    TZ=UTC

EXPOSE 8080
VOLUME ["/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
    CMD curl -fsS "http://127.0.0.1:${SERVER_PORT:-8080}/api/v1/bootstrap/status" >/dev/null || exit 1

ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS:-} -jar /app/flowloom-core.jar"]
