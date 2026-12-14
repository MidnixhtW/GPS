# Private Nav server bundle

One Docker Compose bundle that runs a complete Private Nav server for one US
state: map tiles, routing with live traffic, search, and the hub (reports,
speeds, official incidents). Built from OpenStreetMap data on your server, so
no third-party map, routing or search service sees your users.

## Setup as the host experiences it

1. **Get a server** and point a domain name at it (an `A`/`AAAA` record).
   Install Docker with the Compose plugin. Open ports 80 and 443.
2. **Configure:**
   ```sh
   git clone https://github.com/MidnixhtW/GPS.git private-nav
   cd private-nav/bundle
   cp private-nav.example.toml private-nav.toml
   $EDITOR private-nav.toml     # state, domain, name, feeds
   ```
3. **Build:** `./setup.sh`. It prints each stage and how long it took, and
   stops at the first problem with a message saying what to fix. A bad config
   (misspelled state, a feed key over `http://`) stops it before anything is
   downloaded. Re-running skips stages that already finished.
4. **Start:** `docker compose up -d`, then open `https://<domain>/status`.

### Server size

Estimated, not yet measured, for one state the size of Georgia: 4 CPU cores,
**16 GB RAM**, 100 GB SSD.
The memory is needed during setup (Nominatim import and the tile build);
the running server needs about 4 GB. Larger states need more; measured
numbers will be recorded in [VERIFY.md](VERIFY.md). Heap sizes can be set with
`TILES_HEAP` and `PHOTON_HEAP` (default 3g).

### What each stage does and downloads

| Stage | Does | Downloads from |
|---|---|---|
| `prepare` | Checks `private-nav.toml`, works out the download URLs | nothing |
| `download` | Fetches the state extract and its boundary, checks the MD5 | `download.geofabrik.de` (`<state>-latest.osm.pbf`, `.md5`, `.poly`), or your `extract_url` |
| `routing` | Valhalla routing graph, the live-traffic file, segment index and segment tiles | nothing |
| `tiles` | Map tiles (`<state>.pmtiles`) with Planetiler and the Protomaps profile | Natural Earth and OSM water/land polygons (Planetiler `--download`); Maven Central and the basemaps source when the image is built |
| `www` | Map style, fonts and sprites | `github.com/protomaps/basemaps-assets` at a pinned commit, checked against a SHA-256 tree hash |
| `search` | Starts a temporary Nominatim, imports the extract, builds the Photon search index, then deletes Nominatim and its database | nothing (Docker images only) |
| `finalize` | Writes `data/build.json`, `data/hub/hub.toml` (coverage polygon from the `.poly`) and `.env` | nothing |

Docker images are pinned by tag: `caddy:2.11.9`, `mediagis/nominatim:5.1`,
`python:3.12.16-slim-bookworm`, `eclipse-temurin:21.0.13.1_2-jre-noble`,
`maven:3.10.2-eclipse-temurin-21-noble`. Photon 1.3.0 and the Caddy test
binary are checked against recorded checksums.

Everything setup writes is under `data/`; `.env` holds Caddy's settings and
the temporary Nominatim password.

### Changing the config, refreshing the map

`./setup.sh --refresh` rebuilds everything from a fresh extract into
`data/next/` while the server keeps running, then swaps it into place and
keeps the old build in `data/previous/` until the next refresh. Load the new
build with `docker compose up -d --force-recreate`. An interrupted refresh
resumes when you run `./setup.sh --refresh` again.

After editing `private-nav.toml` (name, domain, feeds), run `./setup.sh`
again: it notices the change, checks the file, rebuilds the map style and the
server config, and skips the rest. Then `docker compose up -d --force-recreate`.
A different `state` needs `./setup.sh --refresh`; plain `./setup.sh` stops and
says so.

After a map rebuild the segment index changes; for a few minutes, speed
reports sent by apps that still hold the old segment tiles may be rejected.

## Reading `/status`

`https://<domain>/status` (and `/status.json`) shows: server name and hub
version; the map data (state, OSM data date, build time, version); whether
the traffic writer is on, when it last wrote and how many road segments
currently carry a live speed; counts of visible user reports, official
incidents and published speeds; and, per official feed, the last attempt and
its result, the last success, and how many incidents it currently supplies.
Feed health is kept in memory and starts empty after a restart.

If the traffic writer shows as off, the hub found that `traffic.tar` and
`segments.csv` are from different builds; run `./setup.sh --refresh`.

## Privacy

What the server sees: the route requests (start, destination, waypoints),
search text, the map tiles a phone loads, and the anonymous reports and
speeds the app sends. Nothing ties these to an account; there are no
accounts.

What it keeps: reports and speeds, in the hub's database, for the short
lifetimes set in the hub (see `hub/README.md`). No IP addresses, no routes,
no searches, no tile requests.

Logs:
- **Caddy** has no access log. Per-request error logs, handler logs (the
  reverse proxy logs every request a phone abandons mid-response) and Go's
  HTTP server log are excluded, because their entries contain the client
  address and the full request URI. Certificate and start-up messages are
  kept.
- **router** (Valhalla) and **photon** discard all output and run with Docker
  logging off (`logging: driver: none`): their logs would contain
  coordinates and search text. Health is checked over HTTP instead.
- **nominatim** and **photon-import** (setup only) also run with logging off.
  If an import fails, re-run it with logging on to see why
  (`docker compose --profile setup up nominatim`, without `-d`).
- **hub** logs start-up, feed and traffic-writer messages; it never logs
  client addresses, coordinates or request URLs.

Only Caddy publishes ports. Router, Photon and the hub are reachable only
through Caddy, and only these paths: `/.well-known/private-nav`, `/v1/*`,
`/status`, `/status.json` (hub); `/routing/route` (Valhalla's route action,
nothing else); `/search/api` and `/search/reverse` (Photon); static
`/tiles/*` and `/segments/*`. Everything else is a 404.

## Contract for the app (Plan 3)

- Server info: `GET /.well-known/private-nav` gives the service URLs
  (`routing`, `search`, `tiles`, `segments`) and `map_data.version`.
- Routing: `POST /routing/route` with Valhalla's JSON. Send
  `"date_time": {"type": 0}` so live speeds apply. Send closures as
  `exclude_polygons`.
- Segments: `<services.segments>/12/<x>/<y>.json` (gzip available). The
  `segments` URL already ends in the build version
  (`https://<domain>/segments/<map_data.version>`), so a new build gives new
  URLs. Each segment is
  `{"w": way_id, "i": index, "c": road_class, "g": polyline6}` in travel
  direction. `(w, i)` is the segment identity for `POST /v1/speeds`.
- Live speeds for display: `GET /v1/speeds?tile=12/x/y`.
- Map: `tiles` points at `style.json`, whose source is
  `pmtiles://https://<domain>/tiles/<state>.pmtiles`.

## Map style

`www-template/style.json` was generated once from `@protomaps/basemaps`
**5.7.2** (light theme, English labels) and committed, with two placeholders
that the `www` stage fills in: `{TILES_URL}` and `{ASSETS_URL}`. To
regenerate it with the committed generator:

```sh
cd www-template
npm install @protomaps/basemaps@5.7.2
node generate-style.mjs > style.json
```

If a new style uses other fonts, update `FONT_DIRS` and the pinned tree hash
in `builder/privatenav_setup/www.py` (the tests check the style only uses
shipped fonts).

Pins: basemaps (tile profile) commit `42ffaaa4a85a41bfcb23e43cc0f5b492a5eca123`
(Planetiler 0.10.2); basemaps-assets commit
`028c18f713baecad011301ff7a69acc39bcc2ae7`.

## Licenses and attribution

- Map data © OpenStreetMap contributors, ODbL. The attribution is in the
  style and must stay visible in the app.
- Protomaps basemap style (CC0) and tile profile (BSD-3-Clause); fonts are
  Noto Sans (SIL OFL 1.1, shipped with its `OFL.txt`); sprites from
  basemaps-assets (CC0).
- Valhalla (MIT), Photon (Apache-2.0), Nominatim (GPL-2.0, setup only, not
  distributed), Caddy (Apache-2.0), Planetiler (Apache-2.0).
- Natural Earth (public domain) and OSM-derived water polygons (ODbL) in
  the low-zoom tiles.
- This bundle: see [LICENSE](LICENSE).

## Tests

```sh
cd bundle/tests
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/pytest -v          # -m "not slow" skips the Photon jar test
```

They build Valhalla on a small invented street grid, run the hub and
Valhalla together to show a speed report changing a route's ETA, run the
pinned Caddy binary against the Caddyfile, and run `setup.sh` against a fake
`docker`. What only a real server can show is listed in
[VERIFY.md](VERIFY.md).
