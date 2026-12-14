# Private Nav v2 "offline-first": Design

*Status: approved by the project-owner stand-in (docs/decisions/owner-proxy-log.md, 2026-12-14 v2 entries). Date: 2026-12-14.*
*Binding inputs: docs/superpowers/specs/2026-12-14-private-nav-design.md (privacy rules 1-7, threat model, anti-goals), docs/superpowers/specs/2026-12-14-v1.1-upgrade-design.md, docs/design/2026-12-14-app-ux-design.md, bundle/README.md, the recon notes summarized in "Background" below.*

> **For the real owner: read section 8.1 before anything is published.** v2 adds one new party the app can contact: whoever hosts the map download. By default that is GitHub (owned by Microsoft). It sees the phone's IP address, which state's map was downloaded, and when. It never sees searches, routes or positions. This changes the v1.1 anti-goal "no new third party is ever contacted". You asked for GitHub Release hosting, so the stand-in designed for it. The stand-in may not change the privacy rules, though, so the amended anti-goal in 8.1 waits for your yes. Until then nothing is published, and the app can still get a map with no GitHub contact at all (import from a file, or a mirror you choose).

## 1. Intent

Today a phone needs a self-hosted server (about 16 GB RAM to build) for its map, routes and search. That server sees every origin, destination, search and map view. The owner asked for the map, routing and search to run **on the phone**, from a downloaded state map pack, with Georgia first. The server becomes optional and tiny: a hub for anonymous hazard reports and live traffic speeds only. An automated pipeline builds the pack, and it is offered as a plain static download (GitHub Release files by default).

Why: it is the project's first post-v1 privacy priority (spec, "Threat model"). Nothing about where you go has to leave the phone any more. A side effect is that self-hosting drops from a 16 GB build machine to a hub that runs in about 256 MB.

## 2. Goals

1. **Complete offline GPS with no server.** With a map pack installed and no server added, the app shows the map, searches places and addresses, plans routes with alternatives, guides turn by turn with voice, reroutes, gives junction view, lanes, speed limits, camera alerts (where the pack allows) and fuel, charging and parking along the route. It makes no network request at all, except a map download or update that the user started.
2. **Reports and traffic only with a hub.** When the user adds a hub, reports, "Still there?", live traffic colors, live-traffic-aware routes and speed sharing turn on. With no hub, none of these show, and nothing hints that something is missing while driving.
3. **Packs from a pipeline.** A GitHub Actions workflow builds a state pack from OpenStreetMap on a schedule and on demand. The same code builds a tiny fixture pack in CI and in this container. Output: files under 2 GiB each, a signed manifest, and a signed catalog.
4. **Trustworthy downloads from any host.** The app verifies a pack with an Ed25519 key pinned in the app, whoever served the bytes: GitHub, a mirror, a hub, or a file the user copied over. The pack URL can be changed.
5. **Server mode keeps working.** A user with the full v1 bundle server can keep using it. When a pack covers a trip, routing, search and the map run on the phone instead.
6. **Tiny hub.** A hub-only bundle (Caddy + hub) needs no Valhalla, Photon, Nominatim or map build.

## 3. Non-goals (v2)

- Seamless multi-pack display. One pack's map shows at a time: the pack under the map's center. Routing works within one pack's routing area (state plus a border buffer, section 6.3). Regional multi-state packs are a pipeline option, not a v2 deliverable.
- Partial or streaming pack use (map tiles before routing has finished downloading). A pack is installed whole, after it has been verified.
- Delta updates inside a file. An update re-downloads only the files whose hash changed.
- Reverse geocoding, address interpolation, TIGER or OpenAddresses imports.
- iOS and web. Their pack readers come later from the same formats.
- The speed-report spoofing fix, relays (Tor/OHTTP), Android Auto. These stay on their existing tracks.
- Automatic background update checks on by default (section 6.6).

## 4. Anti-goals (fails if any happen, even if it works)

- Any request carries an origin, destination, search text or map viewport when a pack covers it.
- The app contacts the pack host without the user starting a download or check, or before the user has seen what the host learns.
- The app installs or uses a pack whose manifest signature or file hashes do not verify against a pinned (or user-added) key.
- A pack download sends any identifier: no cookies, no custom User-Agent with an install id, no query strings beyond the file name, no `If-None-Match` (existing rule).
- Native code (Valhalla) opens a network connection. `tile_url` is never set, and the app passes no HTTP client to it.
- Every v1 anti-goal and privacy rule 1-7 still holds for the hub.

## 5. Constraints

- Android stack as on main: Ferrostar 0.61, MapLibre Android 13.8 (maplibre-compose 0.13), Kotlin 2.5, AGP 9.5.3, minSdk 26. `android/core` is a plain JVM module, so its tests run in this container. `android/app` tests run under Robolectric.
- Gradle in this container: `--max-workers=1 -Pkotlin.compiler.execution.strategy=in-process`. Maven Central rate-limits this workspace, and valhalla-mobile is only on Maven Central (fetch it once, then it is cached).
- valhalla-mobile is 0.x, has one maintainer, and its native libraries can't run on the JVM. Everything around it goes behind an interface that is tested with fakes, and the native part is checked on a device or emulator (section 11).
- GitHub release assets: each file must be under 2 GiB. The repo is public, so runners have 4 vCPU, 16 GB RAM and 14 GB of disk, and each job is limited to 6 h.
- This container cannot reach Geofabrik or build the Protomaps basemaps jar (Maven Central/osgeo blocked). Container tests use the existing `bundle/tests/fixtures/sample.osm` and a stub tile step. The real Planetiler step runs only in Actions.
- No signing private key is ever committed. Tests generate keys at run time. One committed test vector (public key, message, signature) cross-checks Python and Kotlin, and its private key was thrown away.
- Licenses: valhalla-mobile and Valhalla are MIT. androidx.sqlite is Apache-2.0. BouncyCastle uses the MIT-style BC licence. All are compatible with the app's GPL-3.0. Pipeline code lives with the bundle builder (AGPL-3.0).

## 6. Approaches considered and the picks

### 6.1 On-device routing engine

| Option | Trade-off |
|---|---|
| **A. Valhalla via valhalla-mobile 0.6.6 behind Ferrostar's `CustomRouteProvider` (chosen)** | It is the same engine, request and response as today. `RouteAdapter` still builds the body and parses the reply, and `ValhallaOptions` (costing, closures as `exclude_polygons`, alternates, `date_time`) is unchanged. It uses the same `tiles.tar` the bundle builds, so the segment index and hub contract carry over. Risk: a 0.x single-maintainer dependency, an APK that grows 3-8 MB per ABI, and native 16 KB page alignment to check. |
| B. GraphHopper | Apache-2.0, and Ferrostar knows it. But offline Android has had no official support since 1.0, and it has no per-edge live speeds. A new segment identity would break the hub contract. |
| C. BRouter / OSRM | BRouter's car profile is experimental and has no live traffic. OSRM needs GBs of RAM. Neither fits. |

Pick: **A** (the recon's recommendation with a reason; stand-in rule 2).

### 6.2 Pack hosting and trust

| Option | Trade-off |
|---|---|
| **A. Static files on GitHub Releases by default, with an overridable catalog URL, a pinned offline Ed25519 key, mirrors, file import, and hubs that may advertise a mirror (chosen)** | No bandwidth cap, plain HTTPS Range for resume, stable URLs, and no server for the project to run. The host sees IP, state and time. The user can avoid it with a mirror or a file import. Signing is offline, so repo write access alone can't ship a malicious pack. |
| B. CI-held signing key or Sigstore attestations only | Fully automatic publishing. But anyone who can push to the repo can sign, so the app would trust the repo, not the owner. Rejected as the trust anchor (attestations may still be added later as extra provenance). |
| C. Google Drive / object storage | Drive has virus-scan interstitials and quotas, and links to Google accounts. Object storage costs money (owner only). Rejected. |

Pick: **A** (owner's stated host, and the most private of the free options).

### 6.3 State borders

| Option | Trade-off |
|---|---|
| **A. State plus a 25 km buffer built from neighbor extracts (chosen)** | The pipeline merges the state and its neighbors' Geofabrik extracts, then cuts them at the state polygon buffered by 25 km. Trips to Chattanooga, Jacksonville or across the Savannah River work. Tiles, search and routing all use the same buffered area. It costs more download in CI only, about 10-20 % more pack size. |
| B. Exactly the state polygon | Smallest. But routes to border towns fail, and Geofabrik's own cut-off is close to the line. |
| C. Regional packs only (e.g. "Southeast") | Best for long cross-state trips, but each pack is 3-5 GB to download for someone who drives in one state. Offered later through the same pipeline, which takes a list of states. |

Pick: **A**, with C available as a pack definition (judgment call; more thorough, and simple for the one-state driver).

### 6.4 Segment identity across pack versions (resolves recon item 2)

| Option | Trade-off |
|---|---|
| **A. A stable segment key computed from OSM data, sent instead of `(way_id, index)` (chosen)** | `key = first 8 bytes of SHA-256("pn-seg-v1|way_id|start|second|end")` over the directed edge's shape points as integer microdegrees (the polyline6 integers; amended in P4 fix round 1, first written as 5 rounded decimals), written as 16 lowercase hex characters. It does not depend on Valhalla GraphIds. A road the map didn't change keeps its key across pack versions, so reports from phones on different packs average together. Nothing extra goes on the wire. |
| B. `(way_id, index)` plus a `map` version on every speed item | Exact, but it adds a field to every speed item that splits users into groups by pack version. The hub would also need every version's index and could not merge speeds across versions. |
| C. Keep `(way_id, index)` and hope builds agree | Indexes shift whenever Valhalla splits a way differently, so speeds land on the wrong road. Unsafe. |

Pick: **A** (more private than B and as exact for unchanged roads; stand-in rule 3). When OSM edits split a road, that piece gets new keys. Its speeds then stop merging until the old pack ages out, which is a safe failure.

### 6.5 Live speeds in on-device routes (resolves recon item 3)

The phone writes the published speeds it fetched from the hub (route tiles plus decoys, as today) into its own working copy of the pack's `traffic.tar`. It uses a Kotlin port of the hub's writer (`hub/src/traffic/file.rs`). On Linux, the hub and router already rely on the reader seeing writes to the memory-mapped file in place. Whether that holds on Android is checked **on each device, at install time**, by a probe (section 7.4). The result picks one of three modes. **live**: writes are seen. **reopen**: writes are seen after the Valhalla actor is recreated, which happens at most once per 2 minutes and never during a route request. **off**: routes ignore live speeds, and traffic colors still show. A pack that fails the probe never blocks routing.

### 6.6 Update checks (resolves recon item 4)

Each check tells the host the IP and the state. Pick: **manual by default.** Maps shows "Check for updates". When the pack is more than 60 days old (computed on the phone), the map screen shows a one-time quiet notice. An optional setting, "Check for map updates automatically", is off by default. When on, it checks once every 30 days on unmetered Wi-Fi. The pipeline rebuilds monthly. (More private, stand-in rule 3.)

## 7. Design

### 7.1 Components

**App (`android/core`, JVM, unit-tested)**

| Unit | Job |
|---|---|
| `pack/PackModels.kt` | `Catalog`, `Manifest`, `PackFile`, `Signature` data classes; strict JSON parsing (unknown `format` refused). |
| `pack/PackKeys.kt` | Pinned public keys `{keyId → 32-byte Ed25519}`; the real key is pasted here by the owner (section 9); until then the list holds only a placeholder that verifies nothing, so release builds can't install packs until the owner adds the key. User-added keys come from settings. |
| `pack/SignatureVerifier.kt` | Ed25519 verify (BouncyCastle `Ed25519Signer`, lightweight API, no JCA provider install). |
| `pack/PackSource.kt` | A source = catalog URL + the hosts it may use. GitHub default: `github.com`, `objects.githubusercontent.com`, `release-assets.githubusercontent.com`. A custom mirror or hub: its own host only. Relative URLs resolve against the catalog/manifest URL. |
| `pack/PackDownloader.kt` | OkHttp download with `Range` resume into `<packs>/.partial/<sha256>`; SHA-256 while streaming; gunzip to the unpacked file with its own SHA-256; size limits from the manifest (refuse anything larger). Uses a dedicated client built on the same `HostAllowlist` mechanism with the source's hosts, created per download and dropped after. Redirects only to allowed hosts. No cookies, a fixed `User-Agent: PrivateNav`, no conditional headers. |
| `pack/PackStore.kt` | Layout, atomic install, rollback, delete, free-space math, "files unchanged since installed version" reuse (hard link or copy). |
| `pack/PackRegistry.kt` | Installed packs, their coverage and routing areas, "pack for point", "pack for trip (both ends inside one routing area)". |
| `pack/PackImport.kt` | Reads a `.pnpack` (plain tar: `manifest.json`, `manifest.json.sig`, then the files) from a stream; same verification. |
| `services/Sources.kt` | The choice between local and server, per job (section 7.3). |
| `search/LocalSearch.kt` | FTS5 query, ranking, abbreviations (section 7.6). Uses `androidx.sqlite` with `BundledSQLiteDriver` (FTS5 is compiled in; the framework SQLite is not relied on). |
| `pack/PackData.kt` | Reads `data.sqlite`: segments by zoom-12 tile, segment by key, places by tile. Feeds the existing `SegmentMatcher`, `SpeedSampler`, `Traffic`, `AlongRoute`, `ParkingNear` and `CameraAlerts` unchanged through the current `Segment`/`Poi` types. |
| `speeds/SegmentKey.kt` | The key function (identical to the pipeline's; a shared test vector file). |
| `traffic/TrafficTar.kt` | Port of `hub/src/traffic/file.rs`: index parsing, speed encoding, zeroing, writing by `(tile_id, local edge)`. |
| `traffic/LiveTraffic.kt` | Holds the speeds fetched this trip/viewport (key → km/h, fetched-at), writes them through `TrafficTar`, clears entries older than 15 min, clears all at process start and when no hub is configured. |

**App (`android/app`)**

| Unit | Job |
|---|---|
| `routing/ValhallaEngine.kt` | Interface `route(json): String`, `close()`. `MobileValhallaEngine` wraps `com.valhalla.api.ValhallaActor` (exact class from the AAR; the builder confirms), config written by `LocalValhallaConfig` (core, tested): `tile_extract`, `traffic_extract` (working copy), `admin`, `max_cache_size` 128 MB, `use_lru_mem_cache`, logging off, **no `tile_url`**. |
| `routing/LocalRouteProvider.kt` | `CustomRouteProvider`: `RouteAdapter.fromWellKnownRouteProvider(Valhalla("local://valhalla/route", "auto", options))`, `generateRequest()`, take the body, `engine.route(body)`, `adapter.parseResponse()`. Same options lambda as today. |
| `routing/RoutingProviders.kt` | Picks local or the existing `PrivateNavRouteProvider` per request (section 7.3). |
| `map/LocalStyle.kt` | Loads the pack's `style/style.json`, rewrites `pmtiles://` source to `pmtiles://file://<abs>/tiles.pmtiles`, glyphs and sprite to `file://<abs>/style/...`; then `NightStyle` as today. |
| `packs/PackWorker.kt` | WorkManager `CoroutineWorker` running as a foreground service (`dataSync`), one job per pack; constraints: unmetered network unless the user turned "Wi-Fi only" off; progress, pause, cancel. |
| `ui/maps/*` | Maps screen, pack details, download disclosure sheet, import (SAF `OpenDocument`), trusted keys (advanced). |
| `traffic/TrafficProbe.kt` | Section 7.4. |

**Pipeline (`bundle/builder/privatenav_setup/pack/`, Python, AGPL-3.0)**

`definitions/georgia.toml`, `extract.py` (download state + neighbors, merge, buffer, cut), reuse `routing.build_routing`, `segment_index.build_segments` (+ key), `places.py`, new `search_index.py`, `data_db.py`, `tiles.py` (Planetiler via `bundle/tiles` image or jar; stub in tests), `style.py` (reuse `www.py` assets; write pack-relative style), `package.py` (gzip, hashes, manifest, `.pnpack` tool), `catalog.py`, `sign.py` (verify only in CI; signing in the owner's tool). CLI: `python -m privatenav_setup.pack build --definition georgia --out dist/ [--extract file.pbf] [--tiles-stub]`.

Shared schema files, the single source of truth for Python and Kotlin: `packs/schema/search.sql`, `packs/schema/data.sql`, `packs/schema/segment-key-vectors.json`, `packs/schema/signature-vector.json`, `packs/schema/manifest.schema.json`.

**Workflow** `.github/workflows/packs.yml`: `fixture` job on every push touching pipeline paths (container-equivalent, stub tiles); `fixture-real-tiles` weekly and on dispatch (real Planetiler on the sample); `build` on `schedule` (03:17 UTC on the 2nd of each month) and `workflow_dispatch` (input: definition) which builds Georgia and uploads everything to a **draft** release `pack-<id>-<version>` with `GITHUB_TOKEN` (`contents: write`). Drafts are not public. The owner signs and publishes (section 9).

**Hub (`hub/`, Rust)**

- `SpeedItem` accepts `{"segment": "<16 hex>", "speed_kmh": n}`; legacy `{"way_id","index"}` still accepted when a bundle segment index is loaded (old apps against full servers).
- Segment index loads one or more `segments.csv` files with a new `key` column, keyed by key; road class cap and tile lists as today. `GET /v1/speeds?tile=` returns `[{"segment","way_id","index","speed_kmh"}]`: `way_id`/`index` are the bundle build's when the entry came from it, and the sentinel `0`/`0` for a pack-only entry, because v1.1 apps need both fields to decode the list and no OSM way has id 0 (amended in the final review, I2). v2 apps match by key and ignore the sentinel.
- New optional `[packs]` config: `catalog` URL, `public_keys`, `ids = ["georgia"]`, `refresh_hours = 24`, `keep = 2`, `dir`. The hub fetches the signed catalog, verifies it (`ed25519-dalek`), downloads each listed pack's `segments.csv.gz` (verified by the manifest's hash) for the newest `keep` versions, and loads their union. A hub operator's choice; never affects phones.
- Server info: `services.routing/tiles/search` become optional; new optional `services.packs` (catalog URL on the hub's own host); `features.speeds` and `features.reports` (both true for any hub).
- Traffic writer (`[traffic]`) stays for the full bundle only.

**Bundles**

- Full bundle (`bundle/`): unchanged in behaviour; `segment_index.py` writes the `key` column and segment tiles gain `"k"`. Optional `pack_mirror = true` in `private-nav.toml` runs `tools/mirror-packs.sh` and serves `/packs/` statically; the hub then advertises `services.packs`.
- Hub-only bundle (`bundle/hub-only/`): `docker-compose.yml` (caddy + hub), `hub-only.example.toml`, `setup.sh` that writes `hub.toml` with coverage taken from the verified pack manifest of the chosen pack and `[packs]` pointing at the default catalog. Target: runs in 256 MB RAM, 1 vCPU, 2 GB disk.

### 7.2 Data formats

**Catalog** (`catalog.json` + `catalog.json.sig`, on the rolling release tag `packs`, asset names fixed):

```json
{"format": 1, "updated": "2027-01-02T05:00:00Z",
 "packs": [{"id": "georgia", "name": "Georgia", "version": "2027-01-02",
            "manifest": "../pack-georgia-2027-01-02/manifest.json",
            "download_bytes": 905000000, "disk_bytes": 1350000000,
            "bbox": [-86.0, 30.1, -80.6, 35.2]}]}
```

**Manifest** (`manifest.json` + `manifest.json.sig`, one release per pack version):

```json
{"format": 1, "id": "georgia", "name": "Georgia", "version": "2027-01-02",
 "built_at": "2027-01-02T04:40:00Z", "osm_timestamp": "2027-01-01T21:00:00Z",
 "pipeline_commit": "<git sha>", "valhalla_version": "3.9.3",
 "coverage": {"type": "MultiPolygon", "coordinates": []},
 "routing_area": {"type": "MultiPolygon", "coordinates": []},
 "features": {"camera_alerts": true},
 "probe": {"from": [33.7, -84.4], "to": [33.71, -84.38], "segments": ["9f2c..."]},
 "attribution": "© OpenStreetMap contributors (ODbL). Map style © Protomaps (BSD-3).",
 "files": [
   {"role": "tiles",   "name": "tiles.pmtiles", "url": "georgia-tiles.pmtiles",
    "bytes": 520000000, "sha256": "…", "compression": "none"},
   {"role": "routing", "name": "valhalla/tiles.tar", "url": "georgia-valhalla-tiles.tar.gz",
    "bytes": 210000000, "sha256": "…", "compression": "gzip",
    "unpacked_bytes": 480000000, "unpacked_sha256": "…"},
   {"role": "traffic", "name": "valhalla/traffic.tar", "url": "georgia-valhalla-traffic.tar.gz", "...": "..."},
   {"role": "admins",  "name": "valhalla/admins.sqlite", "url": "...", "...": "..."},
   {"role": "search",  "name": "search.sqlite", "url": "...", "...": "..."},
   {"role": "data",    "name": "data.sqlite", "url": "...", "...": "..."},
   {"role": "style",   "name": "style.tar", "url": "georgia-style.tar.gz", "...": "..."},
   {"role": "hub",     "name": "segments.csv", "url": "georgia-segments.csv.gz", "phone": false, "...": "..."},
   {"role": "license", "name": "LICENSE-DATA.txt", "url": "...", "...": "..."}]}
```

- `coverage` = state polygon buffered 25 km (what the app calls "inside the map"); `routing_area` = same polygon (kept separate so regional packs can differ).
- `phone: false` files are skipped by the app.
- `version` is a date; two builds on one day get `-2`. Ordering is by `built_at`.
- Compression: gzip (`java.util.zip`, no native dependency). PMTiles is already compressed.

**Signature files** (`*.sig`): `{"alg": "ed25519", "key_id": "pn-2027a", "sig": "<base64 64 bytes>"}` over the exact bytes of the signed file.

**`.pnpack`**: an uncompressed POSIX tar of `manifest.json`, `manifest.json.sig`, then each phone file by its `url` name, as published. Made by `tools/make-pnpack.sh <manifest-url>` (downloads and tars), so the release doesn't carry a second copy.

**`data.sqlite`** (`packs/schema/data.sql`):

```sql
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID;     -- version, format
CREATE TABLE segments(key TEXT PRIMARY KEY, way_id INTEGER, idx INTEGER, edge_id INTEGER,
  road_class TEXT, tile_x INTEGER, tile_y INTEGER, shape TEXT) WITHOUT ROWID;  -- shape: polyline6
CREATE TABLE segment_tiles(tile_x INTEGER, tile_y INTEGER, key TEXT,
  PRIMARY KEY(tile_x, tile_y, key)) WITHOUT ROWID;               -- every tile a shape touches (as segment tiles today)
CREATE TABLE places(id INTEGER PRIMARY KEY, k TEXT, lat REAL, lon REAL, n TEXT, m INTEGER,
  s TEXT, d TEXT, tile_x INTEGER, tile_y INTEGER);               -- same fields as place tiles
CREATE INDEX places_tile ON places(tile_x, tile_y);
```

**`search.sqlite`** (`packs/schema/search.sql`):

```sql
CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT) WITHOUT ROWID;
CREATE TABLE entries(id INTEGER PRIMARY KEY, name TEXT, housenumber TEXT, street TEXT,
  city TEXT, kind TEXT, category TEXT, lat REAL, lon REAL, weight REAL);
  -- kind: place | poi | address | street; category: e.g. "Restaurant", "City"
CREATE VIRTUAL TABLE entries_fts USING fts5(name, street, city, alt,
  content='entries', content_rowid='id',
  tokenize="unicode61 remove_diacritics 2", prefix='2 3 4');
CREATE TABLE abbreviations(short TEXT PRIMARY KEY, long TEXT) WITHOUT ROWID; -- st→street, rd→road, hwy→highway, ...
```

`alt` holds expanded and contracted forms ("Peachtree St NE" also as "peachtree street northeast"), written by the pipeline.

**Segment key** (`SegmentKey.kt` and `segment_index.segment_key`):
`hex(sha256("pn-seg-v1|{way_id}|{lat0},{lon0}|{lat1},{lon1}|{latN},{lonN}"))[0:16]` over the edge shape in travel direction (first, second, last point; a two-point shape repeats the last). Each coordinate is the integer `n = round(v·10⁶)`, the same integer polyline6 stores, written as `n/10⁶` with exactly 6 decimals from the integer (`33.750055`, `-0.000001`, `0.000000`). So the key recomputes exactly from the shape `data.sqlite` stores and from Valhalla's own `n·10⁻⁶` doubles. (Amended in P4 fix round 1. The first rule rounded the double to 5 decimals, and at 6th-decimal ties `n·10⁻⁶` and `n/10⁶` rounded apart, so about 15 % of real keys would not have recomputed.) Duplicates within one build (rare loops) get `|n` appended by edge_id order. Vectors in `packs/schema/segment-key-vectors.json` are tested by both languages.

**On the phone:**

```
filesDir/packs/<id>/<version>/      manifest.json, manifest.json.sig, tiles.pmtiles, valhalla/…, search.sqlite, data.sqlite, style/…
filesDir/packs/<id>/current         text file: "<version>", replaced by atomic rename
filesDir/packs/.partial/            resumable downloads (deleted on cancel or success)
noBackupFilesDir/traffic/<id>-<version>.tar   working copy of traffic.tar (live speeds)
```

`packs/` and `traffic/` are excluded from backup and device transfer (`backup_rules.xml`, `data_extraction_rules.xml`). The previous version is kept until the new one has opened every database, loaded the style and routed the probe once. Then it is deleted. If any of those fail, the pointer goes back to the old version and the user sees "The new Georgia map didn't pass its checks. Still using the map from {date}."

### 7.3 Choosing local or server, per job

The rules, in order. A "full server" is a saved server whose info lists routing/tiles/search. A "hub" is any saved server.

| Job | Rule |
|---|---|
| Map | If any pack is installed: the pack under the camera center, else the last pack shown. With no pack: the full server's style (v1 behaviour). |
| Route | If one pack's `routing_area` contains the start and every stop: local. Else if a full server covers (v1 rules): server, with v1 disclosures. Else: "This trip goes outside your maps. Directions work within Georgia and up to about 15 miles past its border." |
| Reroute / faster-route check | Same rule, using the current position. While local, the off-route recalculation floor is 5 s (CPU and battery). The 15 s privacy floor applies only to server routing. |
| Search | Local in every installed pack, ranked by distance from the phone. With a full server saved and no local result: one row "Search {server} instead" (user taps; never automatic). With no pack: the v1 server search. |
| Segments, places, cameras | Local from `data.sqlite` when the position or route is inside a pack. Else the v1 server tiles with decoys. |
| Reports, votes, speeds read and submit | The hub covering the position (v1 `serverFor` rules, hubs only). None: hidden. |

`ServerRegistry.covers()` and `insideCoverage` take the union of hub and full-server coverage for hub features, and pack coverage for navigation features. The "outside your server's area" copy is used only for hub features; navigation now talks about maps.

### 7.4 Traffic probe (device check built into the app)

It runs once per installed pack version, when a hub is configured and the first trip starts. It takes about a second and makes no request.

1. Route `probe.from → probe.to` locally and record the duration (d0).
2. Write 5 km/h on `probe.segments` into the working traffic file.
3. Route again (d1). If d1 ≥ 1.5 × d0, the mode is **live**.
4. Otherwise recreate the actor and route again (d2). If d2 ≥ 1.5 × d0, the mode is **reopen**. Otherwise the mode is **off**.
5. Zero the probe segments and store the mode with the pack version.

Settings → Maps → Georgia shows "Live traffic in routes: On", "On (refreshes every 2 min)" or "Not available on this phone". The pipeline picks the probe pair on a primary road 1-3 km long with no alternative within 1.5× its time, so a real slowdown changes the result.

### 7.5 Local map

`LocalStyle` builds the style from the pack's `style/style.json`. The pipeline writes that file from the bundle's Protomaps 5.7.2 template (`bundle/www-template`) with the placeholders `pmtiles://{tiles}`, `{glyphs}/{fontstack}/{range}.pbf` and `{sprite}`. The fonts are only the ranges the template's Latin labels need, plus 0-1023, which keeps them around 5 MB. MapLibre reads `pmtiles://file://` (supported since 11.7) and `file://` glyphs and sprites. Nothing in the style points at the network. A unit test fails if any URL in a pack style starts with `http`. Outside the pack the map is plain land color, and the coverage edge uses the existing hatched "outside" style with the label "Outside your Georgia map".

### 7.6 Local search

- **Build:** pyosmium over the buffered extract, with these rows:
  - `place`: city, town, village, hamlet, suburb or neighbourhood nodes. The weight comes from the place type and population.
  - `poi`: named objects tagged amenity, shop, tourism, leisure, healthcare, office, aeroway=aerodrome, railway=station or historic. Areas are reduced to their centroid. The category label comes from a small mapping table, for example "Restaurant".
  - `address`: `addr:housenumber` plus `addr:street`, from nodes and building centroids.
  - `street`: one row per (name, city), at the middle of the longest piece.
- **City:** taken from `addr:city`. If that is missing, the pipeline uses the smallest admin_level 8 boundary that contains the point (shapely STRtree). If there is none, it uses the nearest place node within 15 km.
- **Query:** the input is normalized (lowercase, diacritics removed). Tokens become `tok*` prefix terms, and each abbreviation becomes `(st* OR street*)`. A one-letter token is an exact term (`a`, not `a*`): the prefix index starts at two letters (`prefix='2 3 4'`), and a one-letter prefix would scan every term with that letter (P3 fix round 1). Number tokens filter `housenumber` and are not matched in FTS on their own; a word typed just before a number also matches the two joined (`highway 78` → `("highway"* OR "highway78"*)`), because the pipeline writes road numbers into `alt` as `i75`, `highway78`, `us29` and the like (P4, P3 review M6). The query takes the top 200 by `bm25(entries_fts, 10, 4, 2, 3)`. Each candidate is then rescored as `bm25 + kindWeight + 0.8·ln(1 + km from the phone) − 2·weight` (lower is better, so nearer wins; first written with a minus, corrected in P3, see the owner-proxy log; `weight`, 0 to 1 from the place type and population, added in P4 so a large city can outrank a nearer hamlet of the same name), and the top 10 come back as the existing `SearchResult(name, detail, at)`. When the query has no house number, plain address rows (named `{housenumber} {street}`, or not named) rank after every other row, both in the 200-candidate cut and in the result. This keeps a long street's houses from outranking or crowding out the street; they still fill the list after it (P4 fix round 2, controller ruling). A named building (an address row with its own name) is not plain: it ranks by score like a POI, so one next to the phone beats a same-named street far away (P4 re-review 2). The detail reads "Grid Tower" / "300 Mid St, Atlanta" for a named building, "Atlanta" under a plain address (whose name already is "123 Main St"), or "Restaurant, Decatur".
- **Speed target:** under 150 ms for a three-word query on a mid-range phone. This is a device check.
- The phone's location is used for ranking only on the phone. The search screen note changes to "Searches stay on this phone." Recent places are unchanged.

### 7.7 Downloads and the disclosure

Before the **first** contact with any pack host (the first catalog read for a source), the app shows the disclosure sheet. The copy is final for the mockup step:

> **Download the Georgia map**
> About 900 MB. Needs about 1.4 GB free while it installs.
> **What GitHub sees:** the download comes from GitHub (owned by Microsoft). Like any website, it sees your phone's internet address (IP), that you downloaded the Georgia map, and when. It doesn't see your searches, routes or where you are. Those stay on this phone.
> Don't want that? Download from another source, or import a map file you got some other way.
> [Download over Wi-Fi] · Download now, using mobile data · Other source · Import a file

For a mirror or a hub, the sheet names its host instead ("{host} sees…"). The sheet appears again whenever the source changes, and before the first update check from a new source.

Other details:

- A free-space check runs before download: the download size, plus the unpacked size, plus 10 %.
- Progress appears in a notification and on the Maps screen. A download can be paused and resumed (Range). An interrupted download resumes after a restart.
- Update: the app reads the catalog, then the manifest. Files whose `unpacked_sha256` matches the installed copy are reused. Only the changed ones download.
- Anti-rollback: the app refuses a catalog whose `updated` is older than the newest one it has seen for that source. It refuses a manifest whose `built_at` is older than the installed pack's unless the user chooses "Install older map" in pack details.
- Allowlist: the pack client is the only client that may reach pack hosts, and only while a job runs. The main app client's allowlist is unchanged, holding saved servers only.

### 7.8 UI changes (designed as a mockup with the design skills before UI code, per the owner's standing decision)

- **First run.** The new order is Welcome, then Get your map, then Allow location, then "Reports and traffic (optional)", then the map.
  - **Get your map** lists the packs from a bundled snapshot of the catalog, so reading the list contacts no one. It shows each pack's name and its approximate download size. It also offers "Import a map file" and "I use my own server", which leads to the v1 server flow.
  - **Reports and traffic** reads: "Add a hub to see hazard reports and live traffic from other drivers. Optional. Everything else works without one." It offers the community hub list, "Add by address" and "Not now".
- **Welcome promise line 1** becomes "Maps, search and directions run on this phone."
- **Settings.** A new top row, **Maps**, holds the installed packs (name, date, size, Update, Delete), "Check for updates", "Check automatically" (off), "Download source" (GitHub, Custom, or a hub's mirror), "Wi-Fi only" (on), "Import a map file", and under Advanced, "Trusted map keys". The **Server** row becomes **Hub**, and the full server still appears in the same list.
- **No hub.** The Report button, traffic colors, the "Share road speeds" row and the hands-free report row are hidden, and the "Report hazard" launcher shortcut is not offered (it is a dynamic shortcut published only while a hub is saved; amended in P6 fix round 1). There is no greyed-out control while driving. Settings shows "Reports and traffic: Add a hub".
- **Map server chip.** It shows the pack name with a phone glyph ("Georgia map, on this phone"). With a hub, it also shows the hub name. It still opens What We Send.
- **Map screen.** A quiet notice appears once when the map is older than 60 days: "Your Georgia map is from {month}. [Check for updates]".
- **What We Send.** See section 8.2.

## 8. Privacy changes

### 8.1 New: the pack host (FOR THE REAL OWNER)

v1.1's anti-goal reads: "No new third party is ever contacted; the only network peer is the user's chosen server(s)." v2 needs this amended to:

> The app contacts only (a) the hubs and servers the user chose, and (b) the map download source the user chose, and only when the user starts a download or update check, or has turned on automatic checks. The download source learns the phone's IP address, which map, and when, and nothing else. The app says so before the first contact.

The stand-in may not change privacy rules, so this amendment is **pending the real owner's yes**. The design is built so that:

- the default host is GitHub, which the owner chose;
- the user can avoid GitHub completely: a custom mirror, a hub's mirror, or "Import a map file";
- the app cannot publish packs; publishing a release (which makes the packs public) stays with the owner.

### 8.2 What We Send (new rows; old rows shown only when their condition holds)

- **Intro (no hub):** "Your map, searches and routes stay on this phone. The app goes online only when you download or update a map."
- **When you download or update a map:** "{host} sees your internet address, which map (Georgia) and when. Nothing about your trips." (shown always)
- **When you search:** "Nothing leaves this phone." When a pack covers the area, the v1 server row is replaced by this.
- **When you plan a route:** "Nothing leaves this phone when the trip is inside your maps. Outside them, {server} gets your start, stops and destination." (The second sentence only with a full server.)
- **To draw the map:** "Nothing leaves this phone." (inside a pack)
- **To show reports and traffic:** the v1 tile-plus-decoys copy, plus "The map squares you're looking at go too, for the reports and traffic on them." Only with a hub. (Amended in P6 fix round 1: browsing the map asks the hub for the squares on screen, with no decoys, as v1.1 disclosed under "To draw the map".)
- **While you drive:** the v1 speed copy. Only with a hub and speeds on.
- **Never sent:** adds "Your searches and routes, when they're inside your maps."
- **What the hub could see:** "{hub} sees the reports you send, your votes, the map squares you look at, and map squares around your route plus random ones. It never gets your searches or routes." (Amended in P6 fix round 1, for the same reason.)
- **No map, hub only** (amended in P6 fix round 1): a hub is never searched, routed or asked for map tiles, so those rows read "Nothing is sent."; the hub rows stay. With no map and a full server the screen is v1.1's (plus the download row).
- **Routes with a full server** (amended in P6 fix round 1): the route row also says "While you drive outside them, it gets your spot again if you leave the route or when the app checks for a faster way." (reroutes and faster-route checks, including a trip that drifts out of the maps).

### 8.3 Rule-by-rule

1. **No identity.** Pack downloads send no ids, cookies or conditional headers, and use a fixed User-Agent.
2. **No trips.** With a pack, no request carries a trip. The traffic working file on the phone holds speeds for route tiles plus decoys. It is cleared after 15 min and at app start. It is excluded from backup.
3. **Area, not route.** Reports and speeds along a route are still read by tile with decoys. Browsing the map reads them for the squares on screen, with no decoys, as in v1.1 (decoys scattered around one block of squares wouldn't hide it); What We Send says so (§8.2, amended in P6 fix rounds 1 and 2). Place and segment tiles are now local, so no decoys are needed for them.
4. **Reports.** Unchanged.
5. **Speeds.** Unchanged, except that the segment key replaces `(way_id, index)`. The key carries no more information than the way and the direction.
6. **No IP logs.** Unchanged on the hub. A mirror on a hub uses Caddy with logs off. GitHub's logging is out of our control, which 8.1 discloses.
7. **Transparency.** See 8.2.

**Threat model.** It gets stronger, not weaker. The hub operator now sees only reports, votes and speeds. The pack host sees downloads.

## 9. Signing and publishing (owner's steps; nothing here runs in CI)

`tools/pack-key.sh` uses OpenSSL 3, which is already on the owner's computer:

- `pack-key.sh new <keydir>`: makes a passphrase-encrypted Ed25519 PEM in `<keydir>`, which must be outside the repo (the script refuses otherwise). It prints the key id and the base64 public key, and the Kotlin line to paste into `PackKeys.kt` and the hub's `[packs] public_keys`.
- `pack-key.sh sign <keydir> <file>`: writes `<file>.sig`.
- `pack-key.sh verify <pubkey> <file>`: checks it (CI uses this too).

To publish a pack:

1. Open the draft release that CI made.
2. Download `manifest.json` (a few KB).
3. Optionally run `tools/check-pack-release.sh <tag>`, which downloads the assets and re-hashes them against the manifest.
4. `pack-key.sh sign` the manifest, and upload `manifest.json.sig`.
5. Run `tools/update-catalog.sh <tag>`, which writes the new `catalog.json`. Sign it, then upload it and its `.sig` to the `packs` release (replacing the old assets).
6. Publish the release.

Publishing is owner-only. Until the real key is pasted into `PackKeys.kt` and an app is released with it, release builds can install packs only from user-trusted keys.

## 10. Migration

- **The app becomes 2.0.0.** Existing installs keep their saved servers. On first start after the update, a card on the map says: "Maps can now run on this phone. Download the Georgia map so your searches and routes stay here. [Get the map] [Not now]". Until a pack is installed, everything works as v1.1 did.
- **Settings decoding.** New keys get defaults: `autoUpdateChecks=false`, `wifiOnly=true`, `packSource=default`, `trustedKeys=[]`.
- **Server info.** Servers from before v2 parse with routing/tiles/search present, as now. Hub-only servers parse with those fields absent and are treated as hubs.
- **Hub.** v2 phones send keys. The hub must be v2 to accept them. Against an old hub, a v2 phone's key-style speed items are refused with 400. The phone notices on the first refusal and stops sending speeds to that hub for the trip, which is a safe failure. An old hub is one whose info lacks `features.speeds`; a v2 hub's refusal of one item ("unknown segment" for a key from a pack version it lacks, "speed rejected" above the road-class cap) drops that item only (amended in P5 fix round 1). The full bundle's `./setup.sh --refresh` rebuilds the index with keys.
- **Old apps against a v2 hub.** Legacy items still work where the bundle index is loaded.

## 11. Testing

Everything below runs in CI. Items marked (container) also run here.

- **core (container):**
  - manifest and catalog parsing, including strictness;
  - Ed25519 against `signature-vector.json`, and with keys generated at run time;
  - downloader against MockWebServer: resume, hash mismatch, oversize, redirect to a host that isn't allowed, no cookies and no conditional headers;
  - PackStore install, rollback and reuse;
  - `.pnpack` import;
  - source selection tables;
  - LocalValhallaConfig (no `tile_url`, paths);
  - LocalSearch over a DB created from `search.sql` with BundledSQLiteDriver, covering ranking, abbreviations and house numbers;
  - PackData against `data.sql`;
  - SegmentKey vectors;
  - TrafficTar against a golden `traffic.tar` made by the pipeline fixture and the hub's Rust writer;
  - LiveTraffic expiry.
- **app (container, Robolectric):**
  - LocalRouteProvider with a fake engine (checks that the request body is passed through and the reply is parsed);
  - provider choice;
  - LocalStyle rewriting and the no-`http` check;
  - the Maps screen, disclosure sheet, onboarding and the no-hub driving screen (Report hidden);
  - What We Send rows by state;
  - accessibility sweeps (labels, 48/64 dp targets) on the new screens.
- **pipeline (container):** `pytest bundle/tests/test_pack_*.py`. These tests build a complete fixture pack from `sample.osm` with stub tiles, check the manifest against the JSON schema, check every hash, check that a runtime key signs the result and `pack-key.sh verify` accepts it, and open the search and data DBs and query them. A cross-language test runs the Kotlin core tests against this fixture pack via `-PfixturePack=<dir>`.
- **hub (container):** `cargo test` for key items, legacy items, multi-csv union, catalog refresh against a local file server, and signature refusal.
- **Workflow:** `actionlint` (container) and the `fixture` job on push.

## 12. Device checks (record results in `android/VERIFY-v2.md`)

1. valhalla-mobile 0.6.6 loads on arm64 and x86_64 emulators and on one real mid-range phone, including a device with 16 KB pages (Android 15+). `tools/check-apk.sh` also checks the alignment of every `.so`.
2. A fixture-pack route (androidTest, from the committed `android/app/src/androidTest/assets/fixture-pack/`) matches the server-mode route for the same points.
3. Georgia, Atlanta to Savannah (about 400 km): route time and peak memory. Target under 4 s and under 300 MB. Atlanta to Chattanooga works (border buffer).
4. The traffic probe result on each device tested (live / reopen / off). The ETA changes after hub speeds are written. Long routes are checked for shortcut edges ignoring live speeds.
5. The map renders offline in airplane mode, with no network request. Check with the hub removed and `adb shell dumpsys netstats` showing no traffic for the app after the download.
6. Search speed under 150 ms. "piedmont hospital", "123 peachtree st" and "hartsfield airport" all find the right place.
7. A Georgia pack download over Wi-Fi resumes after airplane mode in the middle. An update reuses the unchanged files.
8. APK growth per ABI is recorded.

## 13. Calls made by the stand-in (owner can reverse; logged)

Valhalla-mobile (6.1A), GitHub default host with signed catalog (6.2A), 25 km buffer (6.3A), stable segment key (6.4A), traffic probe with three modes (6.5), manual updates with optional monthly auto-check off (6.6), gzip, atomic whole-pack install, one pack displayed at a time, 5 s local reroute floor, "Search {server} instead" only by tap, cameras in the Georgia pack (warning apps are legal in the US; app setting still off by default), user-trusted extra keys under Advanced, hub refreshes segment lists from the catalog itself, monthly pipeline schedule, draft releases only from CI.

## 14. Needs the real owner

1. **Section 8.1:** the amended anti-goal for the pack host. Please read it and say yes or no.
2. **Make the signing key** with `tools/pack-key.sh new`, keep it offline, and paste the public key line into the app. This handles a credential, so it is owner-only.
3. **Publishing.** Publishing each pack release and the catalog makes OSM-derived databases public under the ODbL. The pipeline includes `LICENSE-DATA.txt` with the attribution and the source notice. Publishing, and any reading of what the ODbL requires, is yours. GitHub's terms on bandwidth for release assets are also yours to accept.
4. **Optional:** whether the project should run its own mirror (it would cost hosting money).
5. **Two wording edits by the stand-in** (P6): section 8.2's sentence on the viewport squares a hub sees, and section 8.3 rule 3's wording ("area, not route"). Both describe v1.1's behaviour and loosen no rule; please confirm or reword them.
6. **The pack public key in the bundles:** replace the placeholder `bundle/hub-only/pack-public-key.json` with the real public key (both bundles' setup read it).

## 15. Builder-check answers (settled by the stand-in; marked as calls)

The builder check read this document as a fresh builder would. These are its questions and how each was settled.

1. **Where does the onboarding pack list come from without contacting anyone?** `android/app/src/main/assets/packs-catalog.json` is a copy of the published catalog with the signature checked. It is refreshed by `tools/update-catalog.sh --app-snapshot` before each app release. It is used only for names and sizes. The real download always reads the live signed catalog. (Call.)
2. **`ValhallaActor` requires an HTTP client argument?** If the constructor needs one, pass a client whose every call fails ("offline"). `tile_url` stays unset either way. A test checks the generated config and the fact that the engine wrapper is never given the app's OkHttp. (Call.)
3. **Concurrency.** One actor per installed pack version, created lazily, with calls serialized by a mutex. Reopening (traffic mode "reopen") takes the same mutex. The actor closes when the pack is replaced or deleted. (Call.)
4. **The traffic working copy.** It is copied from the pristine `valhalla/traffic.tar` at install and on each app start (this is the "cleared at app start" rule), and deleted with the pack version. (Call.)
5. **The stub tile step.** It writes a valid PMTiles v3 file with one z0 tile and a minimal `protomaps`-layer MVT, using the `pmtiles` PyPI package (BSD). The manifest, hashes and style rewriting are tested exactly as for a real build. Only the tile contents are fake. (Call.)
6. **The androidTest fixture pack.** `tools/make-fixture-pack.sh` builds it from `bundle/tests/fixtures/sample.osm` with stub tiles. It is committed (expected well under 2 MB), and the test trusts its runtime-generated public key, which is written next to it. The private key is discarded after signing. (Call.)
7. **Hubs in the bundled community list.** `community.json` entries gain `"kind": "hub"` or `"kind": "full"`. Older entries default to full. (Call.)
8. **Speed refusals from an old hub.** The phone stops speed items to that hub for the rest of the trip after one 400 answer to a key-style item from a hub whose info lacks `features.speeds` (a v1 hub). A v2 hub's 400 drops only that item (amended in P5 fix round 1). It does not fall back to `(way_id, index)`, because that id is meaningless across builds. (Call.)

Nothing in the check needed the real owner beyond section 14.

## 16. Left to the builder

Exact class names inside the valhalla-mobile AAR, WorkManager details, file layout inside modules, thresholds within the ranges above, the POI category mapping table, Compose layout within the mockup, and the test fixtures' exact contents.
