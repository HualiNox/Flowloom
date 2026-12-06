# syntax=docker/dockerfile:1

FROM rust:1-bookworm AS builder
ARG TARGETARCH
WORKDIR /src
COPY Cargo.toml Cargo.lock ./
COPY crates ./crates
RUN --mount=type=cache,id=cargo-registry,target=/usr/local/cargo/registry,sharing=locked \
    --mount=type=cache,id=cargo-git,target=/usr/local/cargo/git,sharing=locked \
    --mount=type=cache,id=cargo-target-${TARGETARCH},target=/src/target,sharing=locked \
    cargo build --release --workspace --bins && \
    mkdir -p /out && \
    cp /src/target/release/flowloom /src/target/release/flowloomd /out/

FROM debian:bookworm-slim
LABEL org.opencontainers.image.title="Flowloom Agent" \
      org.opencontainers.image.description="Flowloom Agent CLI & Daemon" \
      org.opencontainers.image.source="https://github.com/HualiNox/Flowloom"

RUN apt-get update && \
    apt-get install -y --no-install-recommends ca-certificates bash curl git openssh-client procps tzdata && \
    rm -rf /var/lib/apt/lists/* && \
    mkdir -p /data

COPY --from=builder /out/flowloom /usr/local/bin/flowloom
COPY --from=builder /out/flowloomd /usr/local/bin/flowloomd
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
RUN chmod +x /usr/local/bin/docker-entrypoint.sh

ENV FLOWLOOM_AGENT_HOME=/data \
    TZ=UTC

VOLUME ["/data"]
WORKDIR /data

ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]
