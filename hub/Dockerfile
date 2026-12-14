FROM rust:1.100 AS builder
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release

# reqwest 0.13 checks feed certificates against the system CA store (rustls platform verifier),
# so the runtime image carries ca-certificates.
FROM debian:stable-slim
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system --gid 10001 hub \
    && useradd --system --no-create-home --uid 10001 --gid 10001 hub \
    && mkdir -p /var/lib/private-nav /etc/private-nav \
    && chown hub /var/lib/private-nav
COPY --from=builder /build/target/release/hub /usr/local/bin/hub
USER hub
WORKDIR /var/lib/private-nav
EXPOSE 8080
ENTRYPOINT ["hub", "--config", "/etc/private-nav/hub.toml"]
