# syntax=docker/dockerfile:1

FROM rust:1-bookworm AS builder
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY crates ./crates
RUN cargo build --release --workspace --bins

FROM debian:bookworm-slim
LABEL org.opencontainers.image.title="Flowloom Agent" \
      org.opencontainers.image.description="Flowloom Agent CLI & Daemon" \
      org.opencontainers.image.source="https://github.com/HualiNox/Flowloom"

RUN apt-get update && \
    apt-get install -y --no-install-recommends ca-certificates bash curl git openssh-client procps tzdata && \
    rm -rf /var/lib/apt/lists/* && \
    mkdir -p /data

COPY --from=builder /src/target/release/flowloom /usr/local/bin/flowloom
COPY --from=builder /src/target/release/flowloomd /usr/local/bin/flowloomd
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
RUN chmod +x /usr/local/bin/docker-entrypoint.sh

ENV FLOWLOOM_AGENT_HOME=/data \
    TZ=UTC

VOLUME ["/data"]
WORKDIR /data

ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
