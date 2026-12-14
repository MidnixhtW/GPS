# Private Nav hub

A small server for community-reported road hazards and anonymous speed
aggregates. It takes anonymous hazard reports, confirmations and speed reports,
serves reports by map tile, imports official incidents (WZDx work zones and
511 Events API feeds such as Georgia's 511GA), and
describes itself at `/.well-known/private-nav`. License: AGPL-3.0-only.

**v2 (offline-first apps).** Phones with a map pack identify a road piece by
its stable segment key (`POST /v1/speeds` with `{"segment": "<16 hex>"}`, see
API notes). The hub learns those keys from the bundle's `segments.csv` (its
`key` column) and, with `[packs]`, from the signed segment lists of the map
packs, which it fetches and checks itself. The same hub runs inside the full
server bundle and alone in the [hub-only server](../bundle/hub-only/README.md).

## Configure

Copy `hub.example.toml` and edit it. Fields:

- `name`: display name shown in `/.well-known/private-nav`.
- `listen`: address to bind, e.g. `0.0.0.0:8080`.
- `database`: path of the SQLite file holding reports and official incidents.
- `source` (optional): URL where users can get this hub's source code. It is
  published as `source` in `/.well-known/private-nav`, which is how the hub
  offers its source to network users under AGPL-3.0 section 13. If you run a
  modified hub, point it at your modified source.
- `trust_proxy` (optional, default false): set true only behind a reverse
  proxy you control; the client IP for rate limiting is then the last
  `X-Forwarded-For` entry. Anyone who can reach the hub directly can forge
  that header, so with `trust_proxy = true` the hub's port must be reachable
  only by the proxy (see Run).
- `[coverage]`: GeoJSON Polygon or MultiPolygon (`[lon, lat]` order) for the
  area this hub covers.
- `[services]`: `routing`, `tiles` and `search` URLs that apps should use with
  this hub, and optionally `segments` and `places`, the base URLs of the
  segment tiles and place tiles (fuel, charging, parking, cameras) for the
  running map build (the server bundle sets them), and `packs`, a pack
  mirror's signed catalog on this server's own host. Every entry is optional:
  server info publishes only what is set, so a hub-only server (no
  `[services]` at all, or only `packs`) tells apps it takes reports and
  speeds (`features.speeds` and `features.reports`, true on every hub) but
  never routes, serves map tiles or searches.
- `camera_alerts` (optional, default false): whether apps may offer speed and
  red-light camera alerts in this area, published as
  `features.camera_alerts`. Leave it off where warning of cameras is illegal.
- `[packs]` (optional): segment lists from the signed map pack catalog, so
  v2 apps (maps on the phone) can share speeds with this hub. `catalog` is the
  catalog URL (https only, or http on this machine), `public_keys` the keys
  that may sign it (`[{ key_id, public_key }]`, as `tools/pack-key.sh new`
  prints), `ids` the packs whose lists to keep, `keep` (default 2) how many
  versions of each, `refresh_hours` (default 24) how often to check, and `dir`
  the folder the hub writes to (it writes nowhere else). The hub checks the
  catalog's and each manifest's Ed25519 signature and the list's hashes; a
  catalog older than one already seen is ignored. Anything that doesn't
  verify keeps the current lists and logs one line naming the step and the
  pack, never a URL. The lists on disk are loaded at startup, before any
  network. The status page shows "Segment lists: georgia 2027-01-02,
  2026-12-02 (refreshed {time})". This is an operator choice and never
  affects phones.
- `[traffic]` (optional): live traffic for a Valhalla router. `segments` is the
  segment index (`segments.csv`) and `file` the router's `traffic.tar`, both
  written by the server bundle's setup; `interval_secs` (default 120) is how
  often published speeds are written. A missing or unreadable index stops
  startup. If the traffic file does not match the index (built separately,
  wrong Valhalla version), the hub logs one line, `traffic data does not
  match segment index; traffic writing disabled`, and keeps running: speeds
  are still accepted and limited by road class, just not written, and the
  file is left untouched. A traffic file that is missing or that the hub may
  not read and write gives `cannot open traffic file (missing, or not
  readable and writable by the hub); traffic writing disabled` instead.
  At startup every speed in the file is reset, so the router never uses
  speeds left from a previous run; a graceful stop (`SIGTERM`, `docker
  compose stop`) resets them all again before the hub exits, and so does a
  crash of the writer itself. The file is only changed in place, never
  replaced.
- **When the hub is down, the router keeps the last speeds it was given.**
  This only happens when the hub dies without a graceful stop (killed, out
  of memory, host crash) or cannot start at all, for example a broken
  `hub.toml` with `restart: unless-stopped` crash-looping it before it reads
  the traffic file. Those speeds stay until the hub starts again. If the hub
  will be down for a while, clear them without starting it:
  `hub --clear-traffic <path to traffic.tar>` (in the server bundle:
  `docker compose run --rm --no-deps hub --clear-traffic /data/valhalla/traffic.tar`).
- `[map]` (optional): `build_info`, the path of the `build.json` the server
  bundle writes. Server info and the status page then show the map data's
  state, OpenStreetMap date, build time and version.
- `[[feeds]]` (optional, repeatable): official incident feeds, each with
  `kind`, `name`, `url` and `api_key`. Feed names must be unique, and a feed
  with an `api_key` must use an `https://` URL (the key travels in the query
  string). Kinds:
  - `wzdx`: a WZDx v4 work-zone feed; `api_key` optional.
  - `ibi511`: a 511 Events API on the IBI platform, such as Georgia's 511GA
    (`url = "https://511ga.org/api/v2/get/event"`); `api_key` required (a
    free developer key from the 511 site; the host accepts that site's
    developer terms). The hub requests `?key=<api_key>&format=json`. Road work
    becomes construction (closed if a full closure), closures become closed,
    and accidents and incidents become stalled vehicle, hazard (debris) or
    crash. The field names (`EventType`, `EventSubType`, `Latitude`,
    `Longitude`, `IsFullClosure`) follow the 511GA documentation and still
    have to be checked against a live response on a real host.
   Feeds are polled every 5 minutes; if a feed fails, its last good
  incidents are kept, but a feed with no successful fetch for 24 hours has its
  incidents dropped. A response that has features but none the hub can use is
  treated as a failure. Incidents of a feed removed from the config are
  deleted at startup.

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

Behind a reverse proxy with `trust_proxy = true`, publish the port on
loopback only, so that only the proxy on the same host can reach it:

    docker run -p 127.0.0.1:8080:8080 ...

Otherwise clients could connect directly and forge `X-Forwarded-For` to dodge
rate limits.

## Status page

`GET /status` (plain HTML, no scripts) and `GET /status.json` show the server
name, hub version, map data, whether live traffic is being written (last write
time, number of road segments with a live speed), counts of visible user
reports, official incidents and published speed segments, and for each
official feed its last attempt, result, last success and incident count. Feed
health is kept in memory and starts empty after a restart. The page holds
totals only: nothing about any user, no locations, no IP addresses.

## API notes

- `POST /v1/reports` returns `201` with `{"id": ...}`. If the report is
  within 50 m of an active report of the same type, it is merged into that
  report as a confirmation and the response carries the existing report's id
  rather than a new one.
- Known v1 limit: there are no accounts, so the hub cannot tell who sent a
  confirmation. One phone can confirm its own report (by reporting it again
  or voting "still there"), which makes it visible. Reports still expire
  (2 hours, 4 hours for closures and construction, counted from the last
  confirmation), "gone" votes remove them, and rate limits cap how many
  reports and votes one IP address can send, which limits the damage.
- `POST /v1/speeds` takes one item. A v2 app sends `{"segment", "speed_kmh"}`,
  where `segment` is the stable segment key (`pn-seg-v1`, 16 lowercase hex
  characters; packs/README.md). An old app sends `{"way_id", "index",
  "speed_kmh"}`, which is accepted only where the bundle's own segment index
  (`[traffic] segments`) is loaded: `(way_id, index)` means nothing across map
  builds. A key that isn't 16 lowercase hex characters is rejected with
  `400 {"error":"bad segment"}`; a segment not in the index (or any item when
  no index is loaded) with `400 {"error":"unknown segment"}`; a speed above
  its road class limit with `400 {"error":"speed rejected"}`. Limits in km/h:
  motorway 200, trunk 180, primary 160, secondary 140, tertiary 120,
  unclassified 100, residential 80, service/other 60. The same key in the
  bundle's index and in pack segment lists (and in several pack versions) is
  one segment, so old and new apps' reports count together.
- The index is the union of the bundle's `segments.csv` and, with `[packs]`,
  the segment lists of the newest pack versions. A `segments.csv` from an old
  bundle build has no `key` column: its rows are legacy-only, known by
  `(way_id, index)`, listed without `segment`, and never match a v2 app's key
  (run `./setup.sh --refresh` to rebuild the index with keys). Pack segment
  lists must have the key column.
- `GET /v1/speeds?tile=12/x/y` returns `[{"segment", "speed_kmh"}]` (whole
  km/h) for published segments (at least 3 reports in the last 15 minutes)
  whose midpoint lies in that zoom-12 tile, for drawing traffic colors. An
  entry from the bundle's own build also has `way_id` and `index` (for old
  apps); a legacy-only row has only those. Without a segment index it returns
  `[]`. Same tile rules as `GET /v1/reports`; not rate limited.

## What this server can see

Version 1 trusts the operator to run the hub as shipped, with logging off.
The hub keeps no access log, issues no cookies, tokens or accounts, and its
own logs contain only startup lines, config errors (line number and reason,
never the line itself, which may hold an `api_key`), feed names with
"fetch failed", "store failed" or "clear failed", the traffic-writer lines
(one of the two "traffic writing disabled" lines, "traffic file flush
failed", "traffic writer stopped") and "purge of expired reports failed".

Even so, the server necessarily sees:

- route requests (origin and destination), searches and map tiles. These are
  served by the server bundle in a later plan, not by this hub binary.
- the anonymous reports, confirmations and speed reports sent to it, and the
  IP address each request comes from.

What the hub stores: reports (type, location rounded to about 10 m, time
rounded to the minute) in SQLite until they expire (SQLite's `secure_delete`
is on, so deleted reports are overwritten in the file rather than left
recoverable), and per-minute speed
counts per road segment in memory only. With live traffic on, the hub also
reads the segment index (a list of road segments, nothing about users) and
writes the current published average speed of each road segment into the
router's traffic file; when a segment stops being published its speed is
cleared. Rate-limit counters are keyed by a
hash of the client IP and an hourly random salt, held in memory only.

An operator who modified the code could log any of the above. Nothing in v1
prevents that; you are trusting whoever runs the hub. Tor and Oblivious HTTP
relay support is the first priority after v1, so that the hub no longer sees
client IP addresses.
