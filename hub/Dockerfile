FROM rust:1.97 AS builder
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release

# reqwest uses rustls with bundled webpki roots, so no system CA store is needed.
FROM debian:stable-slim
RUN groupadd --system --gid 10001 hub \
    && useradd --system --no-create-home --uid 10001 --gid 10001 hub \
    && mkdir -p /var/lib/private-nav /etc/private-nav \
    && chown hub /var/lib/private-nav
COPY --from=builder /build/target/release/hub /usr/local/bin/hub
USER hub
WORKDIR /var/lib/private-nav
EXPOSE 8080
ENTRYPOINT ["hub", "--config", "/etc/private-nav/hub.toml"]
