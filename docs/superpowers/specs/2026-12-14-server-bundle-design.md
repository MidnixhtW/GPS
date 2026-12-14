# Private Nav: Server Bundle Design (Plan 2)

*Status: approved by the project-owner stand-in (see `docs/decisions/owner-proxy-log.md`). Date: 2026-12-14.*
*Parent spec (binding): `docs/superpowers/specs/2026-12-14-private-nav-design.md`.*

## Intent

A host with a small VPS types a US state into one config file, runs one setup script, then `docker compose up -d`, and gets a complete Private Nav server for that state: routing that uses live traffic, map tiles, address search, the existing hub, and HTTPS, with no access logs anywhere. The first real deployment is Georgia. Every automated test runs against a tiny synthetic map area.

## Goals

- One bundle directory (`bundle/`) with `docker-compose.yml`, one host config file, and `setup.sh`.
- Router: Valhalla built from the state's OSM extract, reading a live-traffic file the hub writes every 2 minutes.
- Map tiles: one PMTiles file built from the same extract, plus style, fonts and sprites, served as static files.
- Search: Photon.
- Proxy: Caddy, automatic HTTPS, no access log.
- Hub additions: traffic writer, segment index (so the hub knows which road a segment is and its class), per-road-class speed limits, `GET /v1/speeds?tile=` for traffic colors, an operator status page, the Georgia 511 feed adapter.

## Non-goals (this plan)

- DATEX II adapter: deferred (see Deferred).
- Hub-side closures written into the traffic file. Closures stay as the spec says: the app sends them as areas to avoid (`exclude_polygons`) with route requests.
- Automatic periodic map refresh. The host re-runs `setup.sh --refresh`; the status page shows the map data date.
- Multi-state or non-US regions in the setup script (an `extract_url` override exists, nothing more).
- Building the Android app's use of these services (Plan 3), except where this plan fixes the contract.

## Anti-goals (fails if any happen)

- Any service in the bundle writes a client IP, a request path with coordinates, or a search query to disk or to container logs.
- A user's phone has to contact anyone but the host's own domain.
- The host needs to edit more than the one config file, or understand Valhalla/Photon/Caddy to get running.

## Constraints

- Privacy rules 1–7 and the v1 threat model of the parent spec apply unchanged.
- Runs on a small VPS. Realistic size for Georgia (estimate, verify on first real build): **setup** 4 vCPU / 8 GB RAM / 80 GB disk is comfortable (2 vCPU works, slower); **running** needs about 3–4 GB RAM (Photon heap ~1.5 GB, Valhalla tiles memory-mapped, hub small), 2 vCPU.
- This workspace cannot reach `download.geofabrik.de`, `511ga.org`, `nominatim.org`, `data.transportation.gov`, or GitHub's container blob host, and Docker Hub rate-limits pulls. It *can* reach PyPI, Maven Central, npm, crates.io and GitHub release downloads. That decides what is tested here (see Testing).
- Hub stays AGPL-3.0-only Rust; new bundle scripts are Python 3.12 + bash, also AGPL-3.0.

## Research findings (verified unless marked)

1. **Valhalla live traffic** is a tar (`traffic.tar`) laid out like the routing tile tar: first member `index.bin` (entries `<QLL`: data offset u64, tile id u32, size u32), then one member per graph tile: a 32-byte header `{tile_id u64, last_update u64, directed_edge_count u32, traffic_tile_version u32, spare u32, spare u32}` followed by one 8-byte `TrafficSpeed` per directed edge, indexed by the edge's local id in that tile. `traffic_tile_version` must equal Valhalla's major version (3). Bit layout of `TrafficSpeed` (low bit first): overall speed 7 bits (km/h ÷ 2), speed1/2/3 7 bits each, breakpoint1 8, breakpoint2 8, congestion1/2/3 6 each, has_incidents 1, spare 1. A speed is valid only when breakpoint1 ≠ 0 and overall ≠ 127; overall speed 0 with breakpoint1 ≠ 0 means **closed**. Max 252 km/h. `valhalla_build_extract --with-traffic` creates the zeroed skeleton. Valhalla memory-maps it and reads it as volatile memory, so another process writing **in place** (never replacing the file) is picked up without restart. Live speeds apply only to requests with `date_time` (type 0 = current). Sources: `valhalla/baldr/traffictile.h`, `scripts/valhalla_build_extract`, `test/gurka/test_traffic.cc`, `docs/docs/concepts/speeds.md` in github.com/valhalla/valhalla. **Verified here**: built tiles for a synthetic 3×3 grid with pyvalhalla 3.9.3, wrote speeds into `traffic.tar` through a separate mmap, and a running actor rerouted (ETA 44 s → 165 s, then avoided a closed edge) without restart.
2. **`valhalla_ways_to_edges`** writes `way_edges.txt`, one line per way: `way_id,forward,edge_id,forward,edge_id,…` (auto-drivable, non-shortcut edges, in tile order). It is not in the pyvalhalla wheel, so this design does not depend on it (see segment index).
3. **pyvalhalla 3.9.3** (PyPI, manylinux x86_64/aarch64) ships `valhalla_build_tiles`, `valhalla_build_admins`, `valhalla_build_extract`, `valhalla_service` (the prime_server HTTP server) and Python bindings (`Actor`, `GraphId`, `GraphUtils.get_edge_shape` which returns the shape in the edge's travel direction, tar-index helpers). Verified here: `valhalla_service` serves `/route` over HTTP. Official images exist at `ghcr.io/valhalla/valhalla` (tags `3.9.3`, `latest`; manifests resolve, blobs unreachable from here).
4. **Valhalla logs request lines**: prime_server prints `GET /route?json=…` with full coordinates to stdout even with `logging.type = ""`. Verified here. So router output must be discarded.
5. **Photon** (latest 1.3.0, Java 21, embedded OpenSearch) imports only from a Nominatim database or a Nominatim JSON dump; no direct PBF import. GraphHopper publishes weekly dumps for the world and *selected* countries (not states). Sources: github.com/komoot/photon README and `docs/usage.md`. Nominatim imports a state PBF directly (official docs; `mediagis/nominatim` Docker image, unverified here).
6. **Protomaps**: the `protomaps/basemaps` repo has a Planetiler profile (`tiles/`, Java 21 + Maven, BSD-3) that builds a PMTiles basemap for any area from OSM + Natural Earth + water polygons. Fonts and sprites come from `protomaps/basemaps-assets` (fonts SIL OFL, sprites MIT-derived); the style is CC0 (generated by the `@protomaps/basemaps` npm package). Alternative: `pmtiles extract` (go-pmtiles v1.31.2) of the daily planet build at build.protomaps.com. Sources: READMEs and LICENSE files in those repos.
7. **Caddy** writes no HTTP access log unless a `log` directive is present; automatic HTTPS needs only a domain in the site address. Latest v2.11.9.
8. **Georgia feeds**: 511GA (GDOT, IBI platform) has a documented Events API at `https://511ga.org/api/v2/get/event?key=…&format=json`; a free developer key requires a registered account; throttled to 10 calls per 60 s. Events carry `EventType` (`roadwork`, `closures`, `accidentsAndIncidents`), `EventSubType`, `Latitude`, `Longitude`, `IsFullClosure`, `LanesAffected` (free text), `ID`. The same API runs in WI, NY, ID, LA, NC, AZ, AK and others. No Georgia WZDx feed was found (GDOT had a WZDx demonstration grant; the USDOT feed registry could not be checked from here). Sources: web search snippets of 511ga.org/help/endpoint/event and 511wi.gov docs; field names must be confirmed against a live response on the first real host.

## Approaches considered

| Decision | Options | Pick and why |
|---|---|---|
| Valhalla binaries | (a) official `ghcr.io/valhalla/valhalla:3.9.3` image; (b) our own small image `python:3.12-slim` + pinned `pyvalhalla==3.9.3` | **(b)**. Same binaries for build, serving and the tests that run here; one Python toolchain for the segment index. Version pinned in one place. |
| Segment identity (how app and hub agree what a `(way_id, index)` is) | (a) app calls `trace_attributes` on its route to learn Valhalla edge ids, wire format changes to edge ids; (b) setup publishes **segment tiles**: per zoom-12 tile, every drivable directed edge with its `(way_id, index)`, road class and shape; the app fetches them by tile like reports and matches locally | **(b)**. No extra route-shaped request (more private, rule 2), keeps Plan 1's wire format `{way_id, index, speed_kmh}`, and the same files let the app draw traffic colors anywhere on the map. Cost: static files, some bandwidth. |
| Way/class lookup for the segment index | (a) `valhalla_ways_to_edges` + OSM tags; (b) parse Valhalla tiles in Rust; (c) pyvalhalla: enumerate edges per tile, `locate` (verbose, batched) at each edge's midpoint to read `way_id` and road class | **(c)**. Only stable public APIs, testable here; `locate` with costing `auto` returns only edges a car may drive in that direction, which filters out shortcuts, transit and wrong-way edges for free. Measured: 100 locations in 11 ms. |
| Map tiles | (a) Planetiler + Protomaps profile on the same extract; (b) `pmtiles extract` of Protomaps' daily planet build | **(a)**. Same data date as routing and search, no dependence on a third-party build host. (b) kept as the fallback in Risks. |
| Geocoder | (a) Photon, imported from a throwaway Nominatim import of the state extract during setup; (b) Nominatim as the runtime geocoder; (c) Photon from GraphHopper's country dump, filtered to the state | **(a)**. Type-ahead search like Waze, data from the same extract, no third-party dump. Nominatim's database is deleted after import, so runtime stays light. |
| Setup shape | (a) `setup.sh` runs one-shot build steps with `docker compose run`, then `docker compose up -d`; (b) everything as compose init services | **(a)**. Matches the parent spec literally and lets setup start and remove the temporary Nominatim database. |
| Georgia official feed | (a) new `ibi511` adapter for the 511GA Events API; (b) wait for a GDOT WZDx feed | **(a)** now, and the WZDx adapter stays available for any state that has one. |

## Architecture

```
phone ──HTTPS──> caddy (443, only public port)
                  ├─ /.well-known/private-nav, /v1/*, /status  → hub:8080
                  ├─ /routing/route                           → router:8002/route (only this action)
                  ├─ /search/api, /search/reverse             → photon:2322
                  ├─ /tiles/*      static: <state>.pmtiles, style.json, fonts/, sprites/
                  └─ /segments/*   static: <version>/12/<x>/<y>.json (precompressed .gz)

volume data/ (written by setup, read by services)
  build.json          {state, osm_timestamp, built_at, version, valhalla_version}
  valhalla/           tiles.tar, traffic.tar (hub writes in place), admins.sqlite, valhalla.json
  segments.csv        hub's segment index
  www/tiles/, www/segments/<version>/
  photon/             Photon database
  hub/                hub.toml (generated), hub.db
```

**Service URLs and server info.** Generated `hub.toml` sets `routing = https://<domain>/routing` (app calls `/routing/route`), `search = https://<domain>/search` (Photon `/api` and `/reverse` below it), `tiles = https://<domain>/tiles/style.json`, and a new optional `segments = https://<domain>/segments`. A new optional `[map] build_info = "<path to build.json>"` makes `/.well-known/private-nav` add `"map_data": {"version", "state", "osm_timestamp", "built_at"}`; both new fields are optional so Plan 1 configs still load.

**Style, fonts, sprites.** `bundle/www-template/style.json` is generated once at implementation time from the pinned `@protomaps/basemaps` npm package (light theme, English labels) and committed (CC0), with placeholders `{TILES_URL}` and `{ASSETS_URL}` that setup fills in (`pmtiles://https://<domain>/tiles/<state>.pmtiles`, `https://<domain>/tiles`). Setup downloads `protomaps/basemaps-assets` at a pinned commit (GitHub archive zip, checksum checked) for `fonts/` and `sprites/v4/` (whichever major version the pinned style references). Attribution "© OpenStreetMap contributors" is in the style.

Services in `docker-compose.yml`: `caddy` (`caddy:2.11.9`), `hub` (existing Dockerfile), `router` (our pyvalhalla image), `photon` (our image: `eclipse-temurin:21-jre` + Photon 1.3.0 jar). Setup-only services under the `setup` profile: `builder` (pyvalhalla + pyosmium image), `tiles` (Planetiler/Protomaps jar image), `nominatim` (`mediagis/nominatim`, pinned tag). Only Caddy publishes ports (80, 443). Router and Photon use `logging: driver: none` and their entrypoints send stdout/stderr to `/dev/null`; health is checked with HTTP probes, not logs. Caddy has no `log` directive and `admin off`. Every image tag is pinned.

## Segment index and segment tiles (setup, `builder` image)

`bundle/builder/segment_index.py`, after Valhalla tiles exist:

1. For each graph tile in `tiles.tar` and each directed edge id `0..directededgecount-1`: get the shape (`GraphUtils.get_edge_shape`), take the point halfway along it.
2. Batch midpoints (500 per call) into `Actor.locate` with `costing=auto, verbose=true`; keep the edge only if the response for its midpoint contains an edge with the same `edge_id.value`; read `edge_info.way_id` and `edge.classification.classification`.
3. Per way, sort its kept edges by GraphId value; `index` = position (0-based). This is the identity the hub and app use. Deterministic for a given build.
4. Write `segments.csv` (header line `# version=<version>`, then `way_id,index,edge_id,road_class,tile_x,tile_y` where `edge_id` is the GraphId value and `tile_x/tile_y` is the zoom-12 tile of the midpoint).
5. Write segment tiles: for every zoom-12 tile touched by any shape vertex or the midpoint, `www/segments/<version>/12/<x>/<y>.json` = `{"version": "...", "segments": [{"w": way_id, "i": index, "c": "residential", "g": "<polyline6 of shape in travel direction>"}]}`, plus a `.gz` copy.

`version` = `<state>-<UTC build time YYYYMMDDHHMM>`. It is published in `/.well-known/private-nav` so the app knows which segment tiles match the running hub.

## Traffic writing (hub)

New hub module `traffic/`:

- **Config**: optional `[traffic] segments = "<path>/segments.csv"`, `file = "<path>/traffic.tar"`, `interval_secs = 120` (tests use 1).
- **Load** (startup, if `[traffic]` is configured): read `segments.csv` into `SegmentIndex { by_segment: HashMap<SegmentId, SegmentInfo{edge: EdgeRef, class: RoadClass, tile_x, tile_y}> }`, with `EdgeRef { tile_id: u32 /* tile base GraphId value, as in index.bin */, local: u32 }` derived from the GraphId (level 3 bits, tile 22 bits, id 21 bits). Open `traffic.tar` read-write with `memmap2::MmapMut`, parse `index.bin`, check every referenced tile exists and `local < directed_edge_count` and the header version is 3. Any mismatch → log one line "traffic data does not match segment index; traffic writing disabled", hub keeps running without the writer. The file is never truncated, replaced or resized.
- **Startup clear**: zero every `TrafficSpeed` slot (speeds from a previous run are stale).
- **Every 2 minutes**: `speeds.published(now)` → for each segment in the index, encode and write; for each edge written last cycle but not published now, write 0 (unknown). Set `last_update` (Unix seconds) in each touched tile header.
- **Encoding**: `kmh` clamped to **[2, 252]**, rounded to the nearest even number, `e = kmh / 2`; word = `e | e << 7 | 255 << 28` (overall, speed1, breakpoint1 = 255 meaning one subsegment covering the whole edge; congestion left 0 = unknown). User speeds never produce 0, because 0 means closed.
- **Writes** are aligned 8-byte volatile stores into the mmap (data offsets are 512-aligned, header 32 bytes), so Valhalla never reads a torn word. `flush_async` after each cycle.
- Only `published()` values are written: the ≥3 reports / 15 minutes rule of the parent spec is unchanged.

**Per-road-class speed limits.** With an index loaded, `POST /v1/speeds` rejects (400) a segment not in the index and a speed above its class limit: motorway 200, trunk 180, primary 160, secondary 140, tertiary 120, unclassified 100, residential 80, service_other 60 km/h (designer's call, configurable later). Without an index the Plan 1 global cap of 200 stays.

**Traffic for display.** `GET /v1/speeds?tile=12/x/y` returns `[{"way_id", "index", "speed_kmh"}]` for published segments whose midpoint is in that tile (speed rounded to integer km/h). Same tile rules and 400s as `GET /v1/reports`. Not rate limited.

**Contract for Plan 3 (app):** route requests include `"date_time": {"type": 0}` so live speeds apply; closures go as `exclude_polygons`; segment identity comes from segment tiles of the `version` in server info.

## Status page (hub)

`GET /status` (plain HTML, no scripts) and `GET /status.json`, public through Caddy. Shows: server name, hub version, map data (state, OSM data timestamp, build time, version), traffic writer (enabled?, last write time, edges currently set), counts (visible user reports, official incidents, published speed segments), and per feed: name, kind, last attempt time and result, last success time, current incident count. Nothing per user, no coordinates, no IPs. Feed state is kept in memory by the poll loop (`FeedHealth`), reset on restart.

## Georgia feed (hub)

New adapter kind `ibi511` (`hub/src/feeds/ibi511.rs`): `GET <url>?key=<api_key>&format=json`. Mapping: `roadwork` → `construction` (`closed` if `IsFullClosure`); `closures` → `closed`; `accidentsAndIncidents` → `stalled` if `EventSubType` contains "disabled" or "stall", `hazard` if it contains "debris" or "hazard", else `crash`; other types skipped. Coordinates from `Latitude`/`Longitude`, rounded, validated. Same failure rules as WZDx (keep last good, stale after 24 h, response with items but none usable is a failure). Feeds that carry an `api_key` must use `https://` (config error otherwise), closing a Plan 1 open item.

## Setup as the host experiences it

1. Get a VPS (see size), point a domain at it, install Docker.
2. `git clone …; cd bundle; cp private-nav.example.toml private-nav.toml` and edit:
   ```toml
   state = "georgia"              # US state, as Geofabrik names it
   domain = "nav.example.org"
   name = "Georgia Private Nav"
   # acme_email = "you@example.org"   # optional, for Let's Encrypt notices
   [[feeds]]
   kind = "ibi511"
   name = "511GA"
   url = "https://511ga.org/api/v2/get/event"
   api_key = "your free 511GA developer key"
   ```
3. `./setup.sh` — prints each stage and how long it took: download extract + boundary (`.osm.pbf`, `.md5`, `.poly` from Geofabrik) and verify the checksum → routing graph + traffic file + segment index → map tiles → search index (starts Nominatim, imports, builds Photon, deletes Nominatim) → writes `data/build.json`, `data/hub/hub.toml` (coverage polygon from the `.poly`, simplified with Douglas–Peucker at 0.005° and closed, services URLs on the domain, feeds, `trust_proxy = true`, `[traffic]` paths), Caddy and Valhalla configs. Re-running skips finished stages unless `--refresh`, which builds into `data/next/` and swaps it in at the end.
4. `docker compose up -d`. `https://<domain>/status` shows the map date and feed health.

## Testing (what runs here, what needs a real host)

Runs in this container (`bundle/tests/`, pytest in a venv with pinned `pyvalhalla`, `osmium`, `pytest`; hub via `cargo`):
- A committed synthetic OSM XML fixture (a small invented street grid near Atlanta, our own data) converted to PBF in the test, plus a `.poly` fixture.
- Valhalla build, traffic skeleton, segment index and segment tiles on the fixture.
- Hub Rust unit tests: CSV parsing, GraphId split, encoding bits, writer against a synthetic `traffic.tar`, mismatch detection, class limits, speeds GET, status, `ibi511` parsing.
- End-to-end: hub binary + `valhalla_service` on the fixture; three speed reports make the route ETA rise; no restart.
- Caddy (release binary, pinned) with the generated Caddyfile in HTTP mode: routes reach hub, router and static files (range request on a `.pmtiles`), and Caddy's and the router wrapper's output contains no client IP, path or coordinate.
- `docker compose config` validates the compose file and asserts only Caddy publishes ports and router/photon have logging off.

Real host only (marked in the plan): image builds and pulls, Geofabrik download, Planetiler tile build, Nominatim → Photon import, Let's Encrypt, live 511GA response, Georgia build time and memory.

## Risks

- **Segment tile size** in dense areas (estimate a few hundred KB gzipped per Atlanta tile, unverified). Mitigation later: drop polyline precision to 5, merge opposite directions.
- **Index build time for Georgia** (millions of edges; batch `locate` measured at ~0.1 ms per location, so minutes, unverified at scale).
- **Shortcut edges**: Valhalla may use shortcuts on long routes; live speeds on their base edges may be ignored there. Verify on the Georgia build; if so, set `"shortcuts": false`-equivalent costing or accept.
- **No timezone database** (pyvalhalla lacks `valhalla_build_timezones`): routes log "No timezone"; live traffic is unaffected, time-dependent restrictions use defaults. Add later if needed.
- **511GA field names and terms** come from documentation snippets; confirm with a real key. The host accepts 511GA's developer terms when registering.
- **Planetiler source downloads** (Natural Earth, water polygons) are third-party at setup time. Fallback: `pmtiles extract` from Protomaps' build.
- **MapLibre PMTiles support in the app**: MapLibre Native reads `pmtiles://` sources in recent versions; Plan 3 must confirm its pinned MapLibre version does. If not, add go-pmtiles `serve` behind Caddy as a z/x/y tile endpoint (small change here).
- **Map rebuilds** change segment indexes; speed items sent with the old version during the switch may land on the wrong edge for a few minutes. Accepted.

## Deferred

- **DATEX II adapter**: not needed for Georgia, XML with several national profiles; not cheap. Deferred to the first EU host.
- Hub-side closures in `traffic.tar`, automatic map refresh, timezone database, non-US setup.

## Left to the builder

File layout inside `bundle/`, script structure, exact CSS of the status page, Caddyfile details beyond the routes and rules above, Docker base image patch versions (pin them), test helper structure.
