# Private Nav hub

A small server for community-reported road hazards and anonymous speed
aggregates. It takes anonymous hazard reports, confirmations and speed reports,
serves reports by map tile, imports official WZDx work-zone incidents, and
describes itself at `/.well-known/private-nav`. License: AGPL-3.0-only.

## Configure

Copy `hub.example.toml` and edit it. Fields:

- `name`: display name shown in `/.well-known/private-nav`.
- `listen`: address to bind, e.g. `0.0.0.0:8080`.
- `database`: path of the SQLite file holding reports and official incidents.
- `trust_proxy` (optional, default false): set true only behind a reverse
  proxy you control; the client IP for rate limiting is then the last
  `X-Forwarded-For` entry.
- `[coverage]`: GeoJSON Polygon or MultiPolygon (`[lon, lat]` order) for the
  area this hub covers.
- `[services]`: `routing`, `tiles` and `search` URLs that apps should use with
  this hub.
- `[[feeds]]` (optional, repeatable): official WZDx v4 feeds with `kind =
  "wzdx"`, `name`, `url` and an optional `api_key`. Feeds are polled every
  5 minutes; if a feed fails, its last good incidents are kept.

## Run

With cargo:

    cargo run --release -- --config hub.example.toml

The default config path is `/etc/private-nav/hub.toml`.

With Docker:

    docker build -t private-nav-hub .
    docker run -p 8080:8080 \
      -v /path/to/hub.toml:/etc/private-nav/hub.toml:ro \
      -v private-nav-data:/var/lib/private-nav \
      private-nav-hub

Set `database = "/var/lib/private-nav/hub.db"` in the config so reports live
on the volume. The container runs as a non-root user.

## What this server can see

Version 1 trusts the operator to run the hub as shipped, with logging off.
The hub keeps no access log, issues no cookies, tokens or accounts, and its
own logs contain only startup lines, config errors and feed fetch failures.

Even so, the server necessarily sees:

- route requests (origin and destination), searches and map tiles. These are
  served by the server bundle in a later plan, not by this hub binary.
- the anonymous reports, confirmations and speed reports sent to it, and the
  IP address each request comes from.

What the hub stores: reports (type, location rounded to about 10 m, time
rounded to the minute) in SQLite until they expire, and per-minute speed
counts per road segment in memory only. Rate-limit counters are keyed by a
hash of the client IP and an hourly random salt, held in memory only.

An operator who modified the code could log any of the above. Nothing in v1
prevents that; you are trusting whoever runs the hub. Tor and Oblivious HTTP
relay support is the first priority after v1, so that the hub no longer sees
client IP addresses.
