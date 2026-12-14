# Server Bundle Implementation Plan (Plan 2 of the Private Nav build)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `bundle/` directory that turns one config file naming a US state into a running Private Nav server (hub + Valhalla with live traffic + PMTiles + Photon + Caddy) via `./setup.sh` then `docker compose up -d`, plus the hub additions it needs.

**Architecture:** The hub (Rust) gains a segment index loaded from a CSV the setup writes, an in-place writer for Valhalla's memory-mapped `traffic.tar`, road-class speed limits, a traffic-by-tile endpoint, a status page and a 511GA feed adapter. Setup logic is a small Python package (`privatenav_setup`) run inside a pyvalhalla-based builder image; it builds the routing graph, the traffic skeleton, the segment index and segment tiles, and generates every service config. `setup.sh` orchestrates build stages with `docker compose run`; Caddy is the only public service.

**Tech Stack:** Rust 1.97 (existing hub: axum 0.8, tokio, rusqlite) + `memmap2`; Python 3.12/3.13 with `pyvalhalla==3.9.3`, `osmium==4.4.0`, `pytest` 8.x; Caddy 2.11.9; Photon 1.3.0 (Java 21); Planetiler-based `protomaps/basemaps` profile (Java 21, Maven); `mediagis/nominatim` (setup only); Docker Compose v2.

**Spec:** `docs/superpowers/specs/2026-12-14-server-bundle-design.md` (design for this plan) and its parent `docs/superpowers/specs/2026-12-14-private-nav-design.md`. Read both.

**Later plans (not here):** 3) Android app (uses the contract in the design's "Contract for Plan 3"); 4) voice clips; 5) web; 6) iOS. DATEX II, hub-side closures, automatic map refresh: deferred (see design).

## Global Constraints

- Privacy rules 1–7 of the parent spec are binding. No service writes a client IP, a request path with parameters, coordinates or a search query to disk or to container logs.
- Hub: no access logging; no `tower_http::trace`. Hub logs only startup lines, config errors, feed fetch failures and the one traffic-mismatch line.
- Speeds are written to Valhalla only from `SpeedAggregator::published()` (≥ 3 reports in the last 15 minutes); unchanged from Plan 1.
- Traffic encoding: km/h clamped to [2, 252], `e = round(kmh / 2)` (half away from zero), word = `e | e << 7 | 255 << 28`; never write 0 for a user speed (0 = closed). `traffic_tile_version` must be 3.
- `traffic.tar` is only ever modified in place: never truncated, replaced, resized or renamed by the hub.
- Road-class limits (km/h): motorway 200, trunk 180, primary 160, secondary 140, tertiary 120, unclassified 100, residential 80, service_other 60. Without a segment index: global cap 200.
- Traffic writer interval default 120 s.
- Reports and speeds by tile use zoom-12 tiles only (`parse_tile12`).
- Only Caddy publishes ports (80, 443). Router and Photon containers: `logging: driver: none` and stdout/stderr to `/dev/null`. Caddy: no `log` directive, `admin off`.
- Pinned versions: pyvalhalla 3.9.3, Photon 1.3.0, Caddy 2.11.9, go-pmtiles v1.31.2 (only if fallback used), Planetiler profile from `protomaps/basemaps` at a pinned commit SHA, `basemaps-assets` at a pinned commit SHA, Docker base images by tag.
- Licenses: hub AGPL-3.0-only (unchanged); `bundle/` AGPL-3.0-only (add `bundle/LICENSE` pointer to the repo's AGPL text in `hub/LICENSE`). Map data ODbL with "© OpenStreetMap contributors" in the style.
- Tests must run in this container without Docker daemon access to registries: Python tests use pyvalhalla from PyPI; Caddy and Photon come from GitHub release downloads cached in `bundle/tests/.cache/` (gitignored), checked against SHA-256 values recorded in `bundle/tests/downloads.py`. Steps marked **[real host]** cannot be verified here; record them in `bundle/VERIFY.md` as unchecked items.

## Review Focus

1. `segments.csv` and `traffic.tar` from different builds (edge local id ≥ tile edge count, missing tile, wrong version) → hub logs one line, runs without the writer, speeds still accepted. Test owned by Task 2.
2. Hub restarted with stale speeds left in `traffic.tar` → all slots zeroed at startup, so Valhalla never routes on old traffic. Test owned by Task 2.
3. A published average below 2 km/h (standstill) → written as 2 km/h, not 0, so the road is slow, not closed. Test owned by Task 2.
4. A host config with a typo'd state, missing domain, or an `api_key` on an `http://` feed URL → setup (and hub config load) fails before any download with a message naming the field. Tests owned by Task 6 (setup) and Task 1 (hub config).
5. A Caddy request for a Valhalla action other than route (`/routing/status`, `/routing/tile`), or a path-traversal attempt under `/tiles/../` → 404, never reaches the router or leaves the web root. Test owned by Task 9.

---

## File Structure

```
hub/
  Cargo.toml                    + memmap2 (deps); + tempfile (dev-deps)
  src/
    config.rs                   + TrafficConfig, MapConfig, Services.segments, https-with-key rule
    lib.rs                      + routes GET /v1/speeds, /status, /status.json
    main.rs                     + load index/writer/build info, writer task, feed health
    traffic/
      mod.rs                    RoadClass, EdgeRef, SegmentInfo, SegmentIndex (CSV load)
      file.rs                   TrafficFile (mmap, validate, clear, set), encode_speed
      writer.rs                 TrafficWriter (one cycle: diff published vs last)
    status.rs                   BuildInfo, StatusState, TrafficStatus, HTML/JSON render
    api/mod.rs                  AppState + segments, status
    api/speeds.rs               class limits, unknown segment, GET by tile
    api/info.rs                 + map_data, services.segments
    api/status.rs               /status, /status.json handlers
    feeds/mod.rs                FeedHealth, poll_once -> Option<usize>, poll_feed(health)
    feeds/ibi511.rs             511 Events API adapter
    reports/store.rs            + counts()
  tests/api.rs                  helper updated; new HTTP tests
  tests/fixtures/ibi511_sample.json
bundle/
  LICENSE  README.md  VERIFY.md
  private-nav.example.toml
  docker-compose.yml
  setup.sh
  caddy/Caddyfile
  router/Dockerfile  router/entrypoint.sh
  photon/Dockerfile  photon/entrypoint.sh  photon/import.sh
  tiles/Dockerfile   tiles/build.sh
  builder/Dockerfile
  builder/pyproject.toml
  builder/privatenav_setup/
    __init__.py  __main__.py  states.py  config.py  poly.py  generate.py
    routing.py   segment_index.py
  www-template/style.json
  tests/
    requirements.txt  conftest.py  downloads.py
    fixtures/sample.osm  fixtures/sample.poly  fixtures/private-nav.toml  fixtures/photon-sample.jsonl
    test_config.py  test_poly_generate.py  test_routing_index.py  test_traffic_e2e.py
    test_caddy.py  test_compose.py  test_photon.py  test_setup_sh.py
```

---

### Task 1: Hub segment index and config additions

**Files:**
- Create: `hub/src/traffic/mod.rs`
- Modify: `hub/src/lib.rs` (`pub mod traffic;`), `hub/src/config.rs`, `hub/hub.example.toml` (commented `[traffic]`, `[map]`, `segments` examples), `hub/Cargo.toml`
- Test: unit tests in `hub/src/traffic/mod.rs`, `hub/src/config.rs`

**Interfaces:**
- Consumes: `speeds::SegmentId { way_id: u64, index: u32 }` (Plan 1).
- Produces:
  - `#[derive(Clone, Copy, Debug, PartialEq, Eq)] pub enum RoadClass { Motorway, Trunk, Primary, Secondary, Tertiary, Unclassified, Residential, ServiceOther }` with `fn from_valhalla(s: &str) -> Option<Self>` (names exactly `motorway`, `trunk`, `primary`, `secondary`, `tertiary`, `unclassified`, `residential`, `service_other`) and `fn max_kmh(self) -> f64` (Global Constraints values).
  - `#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)] pub struct EdgeRef { pub tile_id: u32, pub local: u32 }` and `pub fn edge_ref(graph_id: u64) -> EdgeRef` (`level = g & 0x7`, `tile = (g >> 3) & 0x3F_FFFF`, `local = (g >> 25) & 0x1F_FFFF`; `tile_id = (tile << 3 | level) as u32`).
  - `pub struct SegmentInfo { pub edge: EdgeRef, pub class: RoadClass, pub tile_x: u32, pub tile_y: u32 }`
  - `pub struct SegmentIndex { pub version: String, by_segment: HashMap<SegmentId, SegmentInfo> }` with `pub fn load(path: &Path) -> anyhow::Result<Self>`, `pub fn parse(text: &str) -> anyhow::Result<Self>`, `pub fn get(&self, s: SegmentId) -> Option<&SegmentInfo>`, `pub fn len(&self) -> usize`, `pub fn iter(&self) -> impl Iterator<Item = (&SegmentId, &SegmentInfo)>`, `pub fn in_tile(&self, x: u32, y: u32) -> Vec<SegmentId>` (precompute `HashMap<(u32,u32), Vec<SegmentId>>` at load).
  - CSV format (written by Task 7): first line `# version=<version>`, second line header `way_id,index,edge_id,road_class,tile_x,tile_y`, then rows.
  - Config: `pub traffic: Option<TrafficConfig>` (`segments: String, file: String, interval_secs: u64` default 120), `pub map: Option<MapConfig>` (`build_info: String`), `Services.segments: Option<String>`; all `#[serde(default)]`.
  - `config::load` errors when a feed has `api_key` and its `url` does not start with `https://` (message contains the feed name and "https").

- [ ] **Step 1: Write the failing tests**

```rust
const CSV: &str = "# version=sample-202612140600\nway_id,index,edge_id,road_class,tile_x,tile_y\n100,0,33576216,primary,1087,1639\n100,1,100685080,primary,1087,1639\n102,0,369120536,motorway,1087,1639\n";
#[test] fn splits_graph_ids() {
    assert_eq!(edge_ref(33576216), EdgeRef { tile_id: 21784, local: 1 });
    assert_eq!(edge_ref(100685080), EdgeRef { tile_id: 21784, local: 3 });
    assert_eq!(edge_ref(369120536), EdgeRef { tile_id: 21784, local: 11 });
}
#[test] fn parses_index() {
    let ix = SegmentIndex::parse(CSV).unwrap();
    assert_eq!(ix.version, "sample-202612140600"); assert_eq!(ix.len(), 3);
    let s = ix.get(SegmentId { way_id: 102, index: 0 }).unwrap();
    assert_eq!(s.class, RoadClass::Motorway); assert_eq!(s.edge.local, 11);
    assert_eq!(ix.in_tile(1087, 1639).len(), 3); assert!(ix.in_tile(0, 0).is_empty());
}
#[test] fn rejects_bad_index() {
    for bad in ["way_id,index\n1,0\n", "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,5,spaceship,1,1\n",
                "# version=x\nway_id,index,edge_id,road_class,tile_x,tile_y\n1,0,notanumber,primary,1,1\n"] {
        assert!(SegmentIndex::parse(bad).is_err(), "{bad}"); }
}
#[test] fn class_limits() { assert_eq!(RoadClass::Residential.max_kmh(), 80.0); assert_eq!(RoadClass::Motorway.max_kmh(), 200.0);
    assert_eq!(RoadClass::from_valhalla("service_other"), Some(RoadClass::ServiceOther)); }
```

In `config.rs` tests: a TOML with a feed `url = "http://x.test/f"` and `api_key = "k"` → `load` is `Err` and the message contains `"https"`; the same with `https://` loads; `hub.example.toml` still loads; a TOML with `[traffic] segments = "s.csv"\nfile = "t.tar"` loads with `interval_secs == 120`.

- [ ] **Step 2:** `cargo test -p hub traffic config` → FAIL (module missing).
- [ ] **Step 3:** Implement the items above. Duplicate `(way_id, index)` rows are an error.
- [ ] **Step 4:** `cargo test -p hub` → all PASS (Plan 1 tests included; update `sample_config()` in `tests/api.rs` with `traffic: None, map: None` and `segments: None`).
- [ ] **Step 5:** Commit `hub: segment index, road classes, traffic/map config`.

---

### Task 2: Traffic file and writer

**Files:**
- Create: `hub/src/traffic/file.rs`, `hub/src/traffic/writer.rs`
- Modify: `hub/Cargo.toml` (`memmap2 = "0.9"`; dev `tempfile = "3"`)
- Test: unit tests in both files

**Interfaces:**
- Consumes: Task 1 `EdgeRef`, `SegmentIndex`; Plan 1 `SegmentId`.
- Produces:
  - `pub fn encode_speed(kmh: f64) -> u64` (Global Constraints encoding).
  - `pub struct TrafficFile` with `pub fn open(path: &Path) -> anyhow::Result<Self>` (mmap read-write; parse first tar header: name `index.bin`, size from octal field bytes 124..136; entries `<QLL` = data offset u64, tile id u32, size u32 starting at byte 512; for each entry read the 32-byte header and require `traffic_tile_version == 3` and `size == 32 + 8 * directed_edge_count`), `pub fn validate(&self, index: &SegmentIndex) -> anyhow::Result<()>` (every edge's tile present and `local < directed_edge_count`), `pub fn clear_all(&mut self)`, `pub fn set(&mut self, e: EdgeRef, word: u64)` (aligned volatile 8-byte store at `offset + 32 + 8 * local`), `pub fn touch(&mut self, tile_id: u32, unix_secs: u64)` (writes `last_update`), `pub fn flush(&self) -> std::io::Result<()>` (`flush_async`), `pub fn get(&self, e: EdgeRef) -> u64` (tests and status).
  - `pub struct TrafficWriter { file: TrafficFile, index: Arc<SegmentIndex>, last: HashSet<EdgeRef> }` with `pub fn new(file: TrafficFile, index: Arc<SegmentIndex>) -> Self` (calls `clear_all`) and `pub fn apply(&mut self, published: &[(SegmentId, f64)], unix_secs: u64) -> usize` (sets every published segment found in the index, writes 0 to edges in `last` not published now, touches changed tiles, flushes; returns the number of edges currently set). Segments not in the index are skipped.
- Test helper (in `file.rs` `#[cfg(test)]`): `fn synthetic_tar(tiles: &[(u32 /*tile_id*/, u32 /*edges*/)]) -> tempfile::NamedTempFile` writing a ustar archive exactly like `valhalla_build_extract --with-traffic`: member `index.bin` (512-byte header + entries padded to 512), then one member per tile named e.g. `0/002/723.gph` with header `{tile_id, 0, edges, 3, 0, 0}` and zeroed speeds, padded to 512, two zero blocks at the end. Write tar headers by hand (name, mode, size octal, checksum) — no tar crate.

- [ ] **Step 1: Write the failing tests**

```rust
#[test] fn encodes_speeds() {
    assert_eq!(encode_speed(40.0), 68_451_043_860);
    assert_eq!(encode_speed(0.4), 68_451_041_409);   // clamped to 2 km/h, never 0 (closed)
    assert_eq!(encode_speed(300.0), 68_451_057_534); // clamped to 252
}
#[test] fn opens_and_validates() {
    let f = synthetic_tar(&[(21784, 12)]);
    let t = TrafficFile::open(f.path()).unwrap();
    t.validate(&SegmentIndex::parse(CSV).unwrap()).unwrap();
    let small = synthetic_tar(&[(21784, 4)]);              // local 11 out of range
    assert!(TrafficFile::open(small.path()).unwrap().validate(&SegmentIndex::parse(CSV).unwrap()).is_err());
    let other = synthetic_tar(&[(99, 12)]);                // tile missing
    assert!(TrafficFile::open(other.path()).unwrap().validate(&SegmentIndex::parse(CSV).unwrap()).is_err());
}
#[test] fn rejects_wrong_version() { /* synthetic tar, patch the version u32 at header offset 20 to 2, open → Err */ }
#[test] fn writer_clears_stale_slots_on_start() {
    let f = synthetic_tar(&[(21784, 12)]);
    { let mut t = TrafficFile::open(f.path()).unwrap(); t.set(EdgeRef { tile_id: 21784, local: 5 }, 12345); t.flush().unwrap(); }
    let w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), Arc::new(SegmentIndex::parse(CSV).unwrap()));
    assert_eq!(w.file().get(EdgeRef { tile_id: 21784, local: 5 }), 0);
}
#[test] fn writer_sets_and_unsets() {
    let f = synthetic_tar(&[(21784, 12)]);
    let ix = Arc::new(SegmentIndex::parse(CSV).unwrap());
    let mut w = TrafficWriter::new(TrafficFile::open(f.path()).unwrap(), ix);
    let a = SegmentId { way_id: 100, index: 0 }; let b = SegmentId { way_id: 102, index: 0 };
    let unknown = SegmentId { way_id: 999, index: 0 };
    assert_eq!(w.apply(&[(a, 40.0), (b, 1.0), (unknown, 50.0)], 1_797_000_000), 2);
    assert_eq!(w.file().get(EdgeRef { tile_id: 21784, local: 1 }), encode_speed(40.0));
    assert_eq!(w.file().get(EdgeRef { tile_id: 21784, local: 11 }), encode_speed(2.0));
    assert_eq!(w.apply(&[(b, 60.0)], 1_797_000_120), 1);
    assert_eq!(w.file().get(EdgeRef { tile_id: 21784, local: 1 }), 0);
    // reopening the file shows the bytes reached disk
    assert_eq!(TrafficFile::open(f.path()).unwrap().get(EdgeRef { tile_id: 21784, local: 11 }), encode_speed(60.0));
}
```
(`TrafficWriter::file(&self) -> &TrafficFile` is a small accessor.)

- [ ] **Step 2:** `cargo test -p hub traffic` → FAIL.
- [ ] **Step 3:** Implement. Use `memmap2::MmapMut::map_mut`; stores via `std::ptr::write_volatile(ptr as *mut u64, word.to_le())` after asserting 8-byte alignment of the absolute offset. File length is checked against every entry's `offset + size` at open.
- [ ] **Step 4:** `cargo test -p hub` → PASS; `cargo clippy -p hub -- -D warnings` → clean.
- [ ] **Step 5:** Commit `hub: Valhalla live-traffic file writer`.

---

### Task 3: Speeds API: class limits, unknown segments, traffic by tile

**Files:**
- Modify: `hub/src/api/mod.rs` (AppState), `hub/src/api/speeds.rs`, `hub/src/speeds.rs`, `hub/src/lib.rs`, `hub/tests/api.rs`, `hub/README.md` (API notes)
- Test: `hub/tests/api.rs`, unit test in `speeds.rs`

**Interfaces:**
- Consumes: Task 1 `SegmentIndex`, `RoadClass::max_kmh`.
- Produces:
  - `AppState` gains `pub segments: Option<Arc<SegmentIndex>>` (and, in Task 4, `pub status: Arc<StatusState>`).
  - `SpeedAggregator::add_capped(&self, seg: SegmentId, speed_kmh: f64, max_kmh: f64, now: i64) -> Result<(), SpeedRejected>`; existing `add` = `add_capped(.., MAX_SPEED_KMH, ..)`.
  - `SpeedAggregator::published_for(&self, segs: &[SegmentId], now: i64) -> Vec<(SegmentId, f64)>` (same rule as `published`, only for the given ids).
  - `POST /v1/speeds`: with an index, unknown segment → 400 `{"error":"unknown segment"}`, speed above class limit → 400 `"speed rejected"`; without an index, Plan 1 behavior.
  - `GET /v1/speeds?tile=12/x/y` → 200 `[{"way_id": u64, "index": u32, "speed_kmh": i64}]` (rounded) for published segments in that tile; empty array without an index; bad tile → 400 (same `parse_tile12` rules as reports). Not rate limited.
  - Test helper: `test_app_with_index(csv: &str) -> (Router, Arc<FixedClock>)`.

- [ ] **Step 1: Write the failing tests** (`tests/api.rs`, using Task 1's `CSV`, which places all three segments in tile `12/1087/1639`)

```rust
#[tokio::test] async fn residential_limit_applies() { /* index row way 7 index 0 class residential; POST speed 85 → 400; 79 → 204 */ }
#[tokio::test] async fn unknown_segment_rejected_with_index() { /* POST way 999 → 400 body error "unknown segment" */ }
#[tokio::test] async fn without_index_global_cap_only() { /* test_app(): way 999 speed 150 → 204; 250 → 400 */ }
#[tokio::test] async fn traffic_by_tile() {
    /* index CSV; POST way 100 index 0 speeds 30, 40, 50 at the same minute;
       GET /v1/speeds?tile=12/1087/1639 → [{"way_id":100,"index":0,"speed_kmh":40}];
       GET /v1/speeds?tile=12/0/0 → []; tile=13/1/1 → 400 */
}
```

- [ ] **Step 2:** `cargo test -p hub --test api` → new tests FAIL.
- [ ] **Step 3:** Implement. Register `get(api::speeds::list)` on `/v1/speeds` beside the existing `post`.
- [ ] **Step 4:** `cargo test -p hub` → PASS.
- [ ] **Step 5:** Commit `hub: road-class speed limits and traffic by tile`.

---

### Task 4: Map info, feed health, status page, binary wiring

**Files:**
- Create: `hub/src/status.rs`, `hub/src/api/status.rs`
- Modify: `hub/src/api/info.rs`, `hub/src/api/mod.rs`, `hub/src/feeds/mod.rs`, `hub/src/reports/store.rs`, `hub/src/main.rs`, `hub/src/lib.rs`, `hub/tests/api.rs`, `hub/README.md` (status page, traffic config, "What this server can see" now includes traffic/segment files)
- Test: `hub/tests/api.rs`, unit tests in `feeds/mod.rs`, `store.rs`

**Interfaces:**
- Consumes: Tasks 1–3.
- Produces:
  - `#[derive(Deserialize, Serialize, Clone)] pub struct BuildInfo { pub version: String, pub state: String, pub osm_timestamp: Option<String>, pub built_at: String }` + `pub fn load_build_info(path: &Path) -> anyhow::Result<BuildInfo>` (file written by Task 6 as `build.json`).
  - `#[derive(Clone, Serialize, Default)] pub struct TrafficStatus { pub enabled: bool, pub last_write_minute: Option<i64>, pub edges_set: usize }`
  - `#[derive(Clone, Serialize)] pub struct FeedHealth { pub name: String, pub kind: String, pub last_attempt_minute: Option<i64>, pub last_ok: Option<bool>, pub last_success_minute: Option<i64>, pub incidents: usize, #[serde(skip)] pub stale_clock: i64 }` with `pub fn new(name, kind, started: i64) -> Self`.
  - `pub struct StatusState { pub build: Option<BuildInfo>, pub started_minute: i64, pub traffic: Mutex<TrafficStatus>, pub feeds: Mutex<Vec<FeedHealth>> }`; `AppState.status: Arc<StatusState>`.
  - `feeds::poll_once(...) -> Option<usize>` (incident count on success; replaces the `bool`); `feeds::poll_feed(adapter, store, now, health: &mut FeedHealth)` updates attempt/ok/success/incidents and uses `health.stale_clock` for the 24 h rule (replaces `last_success: &mut i64`). Update Plan 1 tests in `feeds/mod.rs` accordingly; their assertions stay.
  - `ReportStore::counts(&self, now: i64) -> rusqlite::Result<(usize /*visible user*/, usize /*official*/)>`.
  - `GET /.well-known/private-nav` adds `"map_data": {version, state, osm_timestamp, built_at}` when `build` is set, and `services.segments` when configured.
  - `GET /status.json` → `{"name","version","started_minute","map_data"|null,"traffic":TrafficStatus,"counts":{"user_reports","official_incidents","speed_segments"},"feeds":[FeedHealth]}`; `GET /status` → `text/html; charset=utf-8`, same facts, no scripts, no external resources.
  - `main.rs`: if `[traffic]` set, load index (error = startup failure, the operator configured it), open + validate the file (failure = one log line `traffic data does not match segment index; traffic writing disabled`, writer off, index still used for limits); spawn writer task every `interval_secs`: `apply(speeds.published(now), unix_secs)` inside `spawn_blocking`, then update `TrafficStatus`. If `[map]` set, `load_build_info` (failure = startup error). Feed loop keeps `Vec<FeedHealth>` in `StatusState.feeds`: clone the entry out, `poll_feed`, write it back (never hold the lock across `.await`).

- [ ] **Step 1: Write the failing tests**

```rust
#[tokio::test] async fn info_has_map_data_when_built() { /* state with build Some(version "sample-1", state "sample") → v["map_data"]["version"] == "sample-1"; services.segments present when set */ }
#[tokio::test] async fn status_json_counts_and_no_personal_data() {
    /* POST two corroborating crash reports; POST 3 speeds on way 100 index 0 (index app);
       GET /status.json → counts.user_reports == 1, counts.speed_segments == 1, feeds == [];
       body text contains neither "203.0.113.7" (the MockConnectInfo IP) nor "40.71" nor "-74.00" */
}
#[tokio::test] async fn status_html() { /* GET /status → 200, content-type starts with "text/html", body contains the hub name and "Map data", no "<script" */ }
```
In `feeds/mod.rs`: `health_tracks_attempts` — FakeFeed Ok(2 incidents) then Err: after first `poll_feed`, `last_ok == Some(true)`, `incidents == 2`, `last_success_minute == Some(10)`; after second, `last_ok == Some(false)`, `incidents == 2`, `last_success_minute == Some(10)`. In `store.rs`: `counts_visible_and_official`.

- [ ] **Step 2:** `cargo test -p hub` → new tests FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `cargo test -p hub` → PASS; clippy clean; smoke: `cargo run -- --config hub.example.toml` then `curl -s localhost:8080/status.json | grep '"traffic"'` prints a line.
- [ ] **Step 5:** Commit `hub: status page, feed health, map data, traffic writer task`.

---

### Task 5: 511 Events feed adapter (`ibi511`)

**Files:**
- Create: `hub/src/feeds/ibi511.rs`, `hub/tests/fixtures/ibi511_sample.json`
- Modify: `hub/src/feeds/mod.rs` (`adapters_from_config`), `hub/README.md`, `hub/hub.example.toml` (commented 511GA example)
- Test: unit tests in `ibi511.rs`

**Interfaces:**
- Consumes: `FeedAdapter`, `OfficialIncident`, `round_coord`, `valid_lat_lon` (Plan 1).
- Produces: `pub fn parse_ibi511(json: &str) -> anyhow::Result<Vec<OfficialIncident>>`; `pub struct Ibi511Feed` (`new(name, url, api_key) -> anyhow::Result<Self>`; fetch = `GET {url}?key={api_key}&format=json`, same 20 s timeout, 20 MiB cap, user agent as `WzdxFeed`); `adapters_from_config` accepts `kind = "ibi511"` and requires `api_key` for it (error names the feed).
- Mapping (from the design): `roadwork` → `construction` (`closed` if `IsFullClosure` is true); `closures` → `closed`; `accidentsAndIncidents` → `stalled` if `EventSubType` (case-insensitive) contains "disabled" or "stall", `hazard` if it contains "debris" or "hazard", else `crash`; other `EventType` skipped. Position from `Latitude`/`Longitude`. Root must be a JSON array. Items present but none usable → error (as WZDx).
- Fixture `ibi511_sample.json`: array of 6 objects with fields `ID`, `EventType`, `EventSubType`, `Latitude`, `Longitude`, `IsFullClosure`, `LanesAffected`: (1) roadwork, not full closure, 33.7490/-84.3880; (2) roadwork, full closure; (3) closures; (4) accidentsAndIncidents subtype "Disabled Vehicle"; (5) accidentsAndIncidents subtype "Crash"; (6) `specialEvents` (skipped). Mark in the README that field names follow the 511GA docs and must be checked against a live response **[real host]**.

- [ ] **Step 1: Write the failing tests**

```rust
#[test] fn parses_sample() {
    let v = parse_ibi511(include_str!("../../tests/fixtures/ibi511_sample.json")).unwrap();
    let kinds: Vec<_> = v.iter().map(|i| i.kind).collect();
    assert_eq!(kinds, vec![ReportType::Construction, ReportType::Closed, ReportType::Closed, ReportType::Stalled, ReportType::Crash]);
    assert_eq!((v[0].lat, v[0].lon), (33.749, -84.388));
}
#[test] fn not_an_array_is_error() { assert!(parse_ibi511(r#"{"error":"bad key"}"#).is_err()); assert!(parse_ibi511("<html>").is_err()); }
#[test] fn bad_coordinates_skipped() { /* array: valid roadwork at 33.75/-84.39, roadwork with Latitude "x", roadwork with Latitude 95.0 → len 1 */ }
#[test] fn ibi511_requires_key() { /* FeedConfig kind "ibi511" api_key None → adapters_from_config Err */ }
```

- [ ] **Step 2:** `cargo test -p hub ibi511` → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** `cargo test -p hub` → PASS.
- [ ] **Step 5:** Commit `hub: 511 Events API adapter for Georgia (511GA)`.

---

### Task 6: Setup package: host config, coverage polygon, generated configs

**Files:**
- Create: `bundle/LICENSE`, `bundle/private-nav.example.toml`, `bundle/builder/pyproject.toml`, `bundle/builder/privatenav_setup/{__init__,__main__,states,config,poly,generate}.py`, `bundle/tests/{requirements.txt,conftest.py}`, `bundle/tests/fixtures/{private-nav.toml,sample.poly}`, `bundle/tests/test_config.py`, `bundle/tests/test_poly_generate.py`, `.gitignore` entries (`bundle/data/`, `bundle/tests/.cache/`, `bundle/private-nav.toml`)
- Test: the two test files

**Interfaces:**
- Produces (Python, `privatenav_setup`):
  - `states.US_STATES: frozenset[str]` — Geofabrik slugs for the 50 states plus `district-of-columbia` (e.g. `georgia`, `new-york`, `north-carolina`).
  - `@dataclass class BundleConfig: state: str; domain: str; name: str; acme_email: str | None; extract_url: str | None; feeds: list[dict]`; `config.load_bundle_config(path: Path) -> BundleConfig` raises `ConfigError(msg)` naming the field for: unknown `state` (message suggests close matches via `difflib.get_close_matches`), missing/empty `domain` or `name`, `domain` containing a scheme or slash, a feed with `api_key` whose `url` is not `https://`, unknown feed `kind` (allowed: `wzdx`, `ibi511`).
  - `config.extract_urls(cfg) -> dict[str, str]` keys `pbf`, `md5`, `poly`: `https://download.geofabrik.de/north-america/us/{state}-latest.osm.pbf`, `…-latest.osm.pbf.md5`, `https://download.geofabrik.de/north-america/us/{state}.poly`; with `extract_url` set, `pbf` = it, `md5` = it + `.md5`, `poly` = None.
  - `poly.parse_poly(text: str) -> list[list[tuple[float, float]]]` (outer rings as `(lon, lat)`; rings whose name starts with `!` are holes and dropped); `poly.simplify(ring, tol: float) -> list[tuple[float, float]]` (Douglas–Peucker, ring kept closed, at least 4 points); `poly.coverage_geojson(rings, tol=0.005) -> dict` (`Polygon` for one ring, else `MultiPolygon`; coordinates rounded to 4 decimals).
  - `generate.build_info(state: str, pbf: Path, now: datetime) -> dict` → `{"version": f"{state}-{now:%Y%m%d%H%M}", "state", "osm_timestamp" (PBF header `osmosis_replication_timestamp` via `osmium.io.Reader`, or None), "built_at" (ISO 8601 UTC), "valhalla_version": "3.9.3"}`.
  - `generate.hub_toml(cfg: BundleConfig, coverage: dict, version: str) -> str` producing a hub config that Task 1's `config::load` accepts: `name`, `listen = "0.0.0.0:8080"`, `database = "/var/lib/private-nav/hub.db"`, `source = "https://github.com/MidnixhtW/GPS"`, `trust_proxy = true`, `[coverage]`, `[services]` (`routing = "https://{domain}/routing"`, `search = "https://{domain}/search"`, `tiles = "https://{domain}/tiles/style.json"`, `segments = "https://{domain}/segments/{version}"`), `[traffic] segments = "/data/segments.csv"`, `file = "/data/valhalla/traffic.tar"`, `[map] build_info = "/data/build.json"`, and the feeds. Use `tomllib`-round-trippable output (write with a small hand serializer; no new dependency).
  - `generate.caddy_env(cfg) -> str` (`.env` lines `SITE_ADDRESS={domain}`, `ACME_EMAIL=` …) consumed by `docker-compose.yml` (Task 9).
- `requirements.txt`: `pyvalhalla==3.9.3`, `osmium==4.4.0`, `pytest==8.*` (pin the exact 8.x you install), `-e ../builder`.

- [ ] **Step 1: Write the failing tests**

```python
def test_loads_example(): cfg = load_bundle_config(FIX / "private-nav.toml"); assert cfg.state == "georgia" and cfg.domain == "nav.example.org"
@pytest.mark.parametrize("patch,field", [({"state": "gorgia"}, "state"), ({"domain": ""}, "domain"),
    ({"domain": "https://x.org"}, "domain"), ({"feeds": [{"kind": "ibi511", "name": "a", "url": "http://x", "api_key": "k"}]}, "https"),
    ({"feeds": [{"kind": "pigeon", "name": "a", "url": "https://x"}]}, "kind")])
def test_rejects(tmp_path, patch, field): ...  # write patched TOML, expect ConfigError whose message contains field
def test_typo_suggests(tmp_path): ...  # state "gorgia" → message contains "georgia"
def test_geofabrik_urls(): assert extract_urls(cfg)["pbf"] == "https://download.geofabrik.de/north-america/us/georgia-latest.osm.pbf"
def test_poly_drops_holes_and_simplifies():
    rings = parse_poly((FIX / "sample.poly").read_text()); assert len(rings) == 1
    g = coverage_geojson(rings); assert g["type"] == "Polygon"; ring = g["coordinates"][0]
    assert ring[0] == ring[-1] and 4 <= len(ring) < len(rings[0])
def test_hub_toml_loads_in_hub(tmp_path):
    (tmp_path / "hub.toml").write_text(hub_toml(cfg, coverage, "georgia-202612140600"))
    subprocess.run(["cargo", "run", "-q", "--manifest-path", str(HUB / "Cargo.toml"), "--example", "check_config", "--", str(tmp_path / "hub.toml")], check=True)
def test_build_info_reads_pbf_header(sample_pbf): bi = build_info("sample", sample_pbf, datetime(2026,12,14,6,0,tzinfo=UTC)); assert bi["version"] == "sample-202612140600"
```
`sample.poly`: Geofabrik `.poly` format (name line, ring `1` with ~40 points around the sample grid including near-collinear points, a `!2` hole ring, `END` lines). Add `hub/examples/check_config.rs` (loads a config path with `hub::config::load`, exits 1 with the error on failure). `sample_pbf` fixture in `conftest.py` converts `fixtures/sample.osm` (Task 7) to PBF in `tmp_path_factory` with pyosmium and sets `osmosis_replication_timestamp=2026-12-13T21:00:00Z` in the header.

- [ ] **Step 2:** `cd bundle/tests && python3 -m venv .venv && .venv/bin/pip install -r requirements.txt && .venv/bin/pytest test_config.py test_poly_generate.py -v` → FAIL (module missing).
- [ ] **Step 3:** Implement. CLI: `python -m privatenav_setup prepare --config <toml> --data <dir>` validates config and writes `data/urls.json`; `finalize` writes `build.json`, `hub/hub.toml`, `.env` (Task 10 wires them).
- [ ] **Step 4:** Same pytest command → PASS.
- [ ] **Step 5:** Commit `bundle: host config, coverage polygon and generated configs`.

---

### Task 7: Routing build, segment index and segment tiles

**Files:**
- Create: `bundle/builder/privatenav_setup/routing.py`, `bundle/builder/privatenav_setup/segment_index.py`, `bundle/tests/fixtures/sample.osm`, `bundle/tests/test_routing_index.py`
- Modify: `bundle/builder/privatenav_setup/__main__.py` (stage `routing`)
- Test: `bundle/tests/test_routing_index.py`

**Interfaces:**
- Consumes: Task 6 `build_info` version string; Task 1 CSV format.
- Produces:
  - `routing.valhalla_config(data: Path) -> dict`: output of `valhalla_build_config` with `--mjolnir-tile-dir data/valhalla/tiles --mjolnir-tile-extract data/valhalla/tiles.tar --mjolnir-traffic-extract data/valhalla/traffic.tar --mjolnir-admin data/valhalla/admins.sqlite`, then `logging = {"type": "", "color": false}`, `httpd.service.listen = "tcp://*:8002"`. Paths are written as `/data/...` when `container=True` (parameter `container: bool = False`).
  - `routing.build_routing(pbf: Path, data: Path) -> Path` runs `valhalla_build_admins`, `valhalla_build_tiles`, `valhalla_build_extract --with-traffic` (each via `subprocess.run(check=True)`, pyvalhalla scripts on `PATH`), removes the loose `tiles/` dir afterwards, returns the config path `data/valhalla/valhalla.json`.
  - `@dataclass class Segment: way_id: int; index: int; edge_id: int; road_class: str; tile_x: int; tile_y: int; shape: list[tuple[float, float]]`
  - `segment_index.build_segments(config: Path, batch: int = 500) -> list[Segment]` (algorithm below).
  - `segment_index.write_csv(segments, path: Path, version: str)`; `segment_index.write_tiles(segments, www: Path, version: str) -> int` (number of tile files) writing `www/segments/<version>/12/<x>/<y>.json` and `.json.gz`, JSON `{"version", "segments": [{"w","i","c","g"}]}` with `g` = polyline6 of the shape in travel direction (implement the standard polyline encoder, precision 1e6).

Algorithm for `build_segments` (the plan fixes it; it is the identity contract):
1. Tiles: `decode_tar_index` on `tiles.tar` (or iterate `index.bin` entries); for each tile `GraphUtils(config).get_graph_tile_header(GraphId(tile))`, edges `GraphId(tileid, level, i)` for `i in range(directededgecount)`.
2. Shape `get_edge_shape(id)`; midpoint = point at half the shape's length (interpolate). Skip edges whose shape is empty.
3. `Actor(config).locate({"locations": [...batch midpoints...], "costing": "auto", "verbose": true})`; for result `k`, keep the edge if some entry in `result[k]["edges"]` has `edge_id["value"] == id.value`; take `edge_info["way_id"]` and `edge["classification"]["classification"]`.
4. Group by way, sort by `edge_id`, `index` = position. `tile_x, tile_y` = zoom-12 tile of the midpoint.

`sample.osm`: a synthetic 3×3 node grid, base 33.7500, -84.3900, spacing 0.005° (nodes 1–9 row-major from south-west), ways: 100 `highway=primary name="South Ave"` (south row), 101 `residential "Mid St"`, 102 `motorway oneway=yes "North Fwy"` (north row, west→east), 103–105 `secondary "Col 0".."Col 2"` (columns, south→north). OSM XML with `version="1"` and a timestamp on every element. Comment at the top: synthetic data written for this project.

- [ ] **Step 1: Write the failing tests**

```python
@pytest.fixture(scope="module")
def built(tmp_path_factory, sample_pbf):
    data = tmp_path_factory.mktemp("data"); cfg = build_routing(sample_pbf, data); return data, cfg
def test_traffic_skeleton_exists(built): data, _ = built; assert (data / "valhalla/traffic.tar").stat().st_size > 0
def test_segment_identity(built):
    _, cfg = built; segs = build_segments(cfg)
    by_way = collections.Counter(s.way_id for s in segs)
    assert by_way[100] == 4 and by_way[102] == 2          # two-way: 2 sections x 2 directions; oneway: 2
    assert sorted(s.index for s in segs if s.way_id == 100) == [0, 1, 2, 3]
    assert {s.road_class for s in segs if s.way_id == 102} == {"motorway"}
    assert all(s.edge_id for s in segs) and len({(s.way_id, s.index) for s in segs}) == len(segs)
def test_deterministic(built): _, cfg = built; assert build_segments(cfg) == build_segments(cfg)
def test_csv_and_tiles(built, tmp_path):
    _, cfg = built; segs = build_segments(cfg); write_csv(segs, tmp_path / "s.csv", "sample-1")
    assert (tmp_path / "s.csv").read_text().startswith("# version=sample-1\nway_id,index,edge_id,road_class,tile_x,tile_y\n")
    n = write_tiles(segs, tmp_path / "www", "sample-1"); assert n >= 1
    tile = json.loads(next((tmp_path / "www/segments/sample-1/12").rglob("*.json")).read_text())
    assert tile["version"] == "sample-1" and {"w", "i", "c", "g"} <= tile["segments"][0].keys()
def test_hub_reads_csv(built, tmp_path): ...  # write_csv then `cargo run --example check_segments -- <csv> <traffic.tar>` exits 0
```
Add `hub/examples/check_segments.rs`: loads `SegmentIndex`, opens `TrafficFile`, `validate`, prints `ok <n>`.

- [ ] **Step 2:** `.venv/bin/pytest test_routing_index.py -v` → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Same command → PASS.
- [ ] **Step 5:** Commit `bundle: routing build, segment index and segment tiles`.

---

### Task 8: End-to-end live traffic test

**Files:**
- Create: `bundle/tests/test_traffic_e2e.py`
- Modify: `bundle/tests/conftest.py` (fixtures `hub_binary` = `cargo build --release` path, `free_port`)
- Test: itself

**Interfaces:**
- Consumes: Tasks 1–7 (hub binary with `[traffic] interval_secs = 1`, `build_routing`, `build_segments`, `write_csv`, `hub_toml`-equivalent config written by the test).

- [ ] **Step 1: Write the test**

```python
def test_reports_slow_the_route_without_restart(built_fixture, hub_binary, free_port):
    # 1. build fixture graph + segments.csv; start valhalla_service <config> 1 (pyvalhalla bin), wait for GET /status 200
    # 2. route A=(33.75,-84.39) → B=(33.75,-84.38), "date_time": {"type": 0}; record eta0 and street names (expect "South Ave")
    # 3. start hub with traffic config (interval_secs = 1), trust_proxy false
    # 4. for each South Ave (way 100) segment in travel direction west→east (index from segments.csv where the edge shape runs west→east):
    #       POST /v1/speeds {"way_id":100,"index":i,"speed_kmh":5} three times
    # 5. poll the route (max 10 s) until eta > eta0 * 2 or the path no longer uses "South Ave"
    # 6. assert that happened; assert valhalla_service process is the same PID (not restarted)
    # 7. stop the hub, start it again → startup clears the file → route returns to eta0 (± 1 s) within 10 s
```
Decode the written word in the test with a `ctypes` bitfield struct mirroring `TrafficSpeed` and assert `overall_encoded_speed == 3` (5 km/h → e = round(2.5) = 3) and `breakpoint1 == 255`, so the Rust encoding is checked against the C layout.

- [ ] **Step 2:** `.venv/bin/pytest test_traffic_e2e.py -v` → expected to PASS once Tasks 1–7 are in; if it fails, fix the hub or builder, not the test.
- [ ] **Step 3:** Commit `bundle: end-to-end live traffic test`.

---

### Task 9: Service images, Caddy and compose file

**Files:**
- Create: `bundle/router/Dockerfile`, `bundle/router/entrypoint.sh`, `bundle/photon/Dockerfile`, `bundle/photon/entrypoint.sh`, `bundle/photon/import.sh`, `bundle/builder/Dockerfile`, `bundle/caddy/Caddyfile`, `bundle/docker-compose.yml`, `bundle/tests/downloads.py`, `bundle/tests/test_caddy.py`, `bundle/tests/test_compose.py`, `bundle/tests/test_photon.py`, `bundle/tests/fixtures/photon-sample.jsonl`
- Test: the three test files

**Interfaces:**
- Consumes: `.env` from Task 6 (`SITE_ADDRESS`, `ACME_EMAIL`), data layout from the design.
- Produces:
  - `router/entrypoint.sh`: `exec "${VALHALLA_SERVICE:-valhalla_service}" "${VALHALLA_CONFIG:-/data/valhalla/valhalla.json}" "${ROUTER_THREADS:-2}" >/dev/null 2>&1`. Image: `python:3.12-slim` + `pip install pyvalhalla==3.9.3`; healthcheck `python -c` GET `http://127.0.0.1:8002/status`.
  - `photon/entrypoint.sh`: `exec java -Xmx"${PHOTON_HEAP:-1500m}" -jar /opt/photon.jar serve -data-dir /data/photon -listen-ip 0.0.0.0 -listen-port 2322 >/dev/null 2>&1`. `photon/import.sh`: `java -jar /opt/photon.jar import -data-dir /data/photon-next -host nominatim -port 5432 -database nominatim -user nominatim -password "$NOMINATIM_PASSWORD" -languages en -country-codes us` then atomically rename `photon-next` → `photon`. Image: `eclipse-temurin:21-jre` + Photon 1.3.0 jar (SHA-256 checked in the Dockerfile).
  - `builder/Dockerfile`: `python:3.12-slim` + `pip install pyvalhalla==3.9.3 osmium==4.4.0` + `privatenav_setup`, entrypoint `python -m privatenav_setup`.
  - `Caddyfile` (env placeholders `{$SITE_ADDRESS}`, `{$HUB_UPSTREAM:hub:8080}`, `{$ROUTER_UPSTREAM:router:8002}`, `{$PHOTON_UPSTREAM:photon:2322}`, `{$WWW_ROOT:/srv/www}`; global `admin off`, `email {$ACME_EMAIL}` only when set): `/.well-known/private-nav`, `/v1/*`, `/status`, `/status.json` → hub; `/routing/route` → router `/route` (`uri strip_prefix /routing`); `/search/api*`, `/search/reverse*` → photon (strip `/search`); `/tiles/*` and `/segments/*` → `file_server` with `precompressed gzip` under `WWW_ROOT`, CORS header not needed; everything else → `respond 404`. No `log` directive.
  - `docker-compose.yml`: services `caddy` (`caddy:2.11.9`, ports `80:80`, `443:443`, `443:443/udp`, env from `.env`, mounts Caddyfile ro, `data/www` ro, volumes `caddy_data`, `caddy_config`), `hub` (build `../hub`, mounts `data/hub/hub.toml` → `/etc/private-nav/hub.toml` ro, `data` → `/data` rw for `traffic.tar`, volume `hub_db` → `/var/lib/private-nav`), `router` (build `router/`, `data` → `/data` ro, `logging: driver: none`), `photon` (build `photon/`, `data/photon` → `/data/photon` ro, `logging: driver: none`); setup-profile services `builder`, `tiles` (Task 10), `nominatim` (`mediagis/nominatim:5.1`, pinned; env `PBF_PATH=/data/extract.osm.pbf`, `IMPORT_STYLE=address`, `NOMINATIM_PASSWORD`; volume `nominatim_db`; `logging: driver: none`), `photon-import` (photon image, entrypoint `import.sh`). All on one internal network; `restart: unless-stopped` for runtime services; hub `depends_on` nothing (it runs without router).
  - `downloads.py`: `fetch(name) -> Path` for `caddy` (`caddy_2.11.9_linux_amd64.tar.gz`, checked against the release `caddy_2.11.9_checksums.txt` SHA-512 line) and `photon` (`photon-1.3.0.jar`, SHA-256 recorded on first implementation and committed as a constant), cached in `bundle/tests/.cache/`.

- [ ] **Step 1: Write the failing tests**

```python
# test_caddy.py — real Caddy binary, fake upstreams (http.server threads that record path, query and headers)
def test_routes(caddy):  # caddy started with SITE_ADDRESS=http://127.0.0.1:<port>, WWW_ROOT=tmp (contains tiles/sample.pmtiles 4096 random bytes)
    assert get("/.well-known/private-nav").upstream == "hub"
    r = get("/routing/route?json=%7B%7D"); assert r.upstream == "router" and r.path == "/route"
    assert get("/search/api?q=Peachtree").upstream == "photon"
    assert get("/routing/status").status == 404 and get("/routing/tile?json=%7B%7D").status == 404
    assert get("/tiles/../Caddyfile").status == 404
    rr = get("/tiles/sample.pmtiles", headers={"Range": "bytes=0-99"}); assert rr.status == 206 and len(rr.body) == 100
def test_forwarded_for_reaches_hub(caddy): assert get("/v1/reports?tile=12/1/1").headers["X-Forwarded-For"].endswith("127.0.0.1")
def test_caddy_logs_nothing_about_requests(caddy):
    get("/search/api?q=SecretPlace"); get("/routing/route?json=%7B%22lat%22%3A33.7491%7D"); get("/nope")
    out = caddy.stop_and_read_output()
    for needle in ("SecretPlace", "33.7491", "/routing", "/search", "/nope", "remote_ip", "client_ip"): assert needle not in out

# test_compose.py — needs only the docker CLI (no daemon): `docker compose -f bundle/docker-compose.yml --env-file <tmp .env> config --format json`
def test_only_caddy_publishes_ports(cfg): assert [n for n, s in cfg["services"].items() if s.get("ports")] == ["caddy"]
def test_private_services_have_no_logs(cfg):
    for n in ("router", "photon", "nominatim"): assert cfg["services"][n]["logging"]["driver"] == "none"
def test_setup_services_are_profiled(cfg):
    for n in ("builder", "tiles", "nominatim", "photon-import"): assert cfg["services"][n]["profiles"] == ["setup"]
def test_images_pinned(cfg): assert all(":" in s["image"] and not s["image"].endswith(":latest") for s in cfg["services"].values() if "image" in s)

# router wrapper silence (in test_caddy.py or its own file): run router/entrypoint.sh with VALHALLA_SERVICE=<pyvalhalla bin path>,
# VALHALLA_CONFIG=<fixture config>; GET /route?json=<coords>; the wrapper's own captured stdout+stderr is empty.

# test_photon.py (mark slow): import fixtures/photon-sample.jsonl (NominatimDumpFile header + 2 Place objects: "Peachtree Street" and "Mid St", country_code "us")
# with `java -jar photon.jar import -import-file <f> -data-dir <tmp>`, serve on a free port via photon/entrypoint.sh-equivalent args,
# GET /api?q=Peachtree → at least one feature named "Peachtree Street"; GET /reverse?lat=33.75&lon=-84.39 → 200.
```

- [ ] **Step 2:** `.venv/bin/pytest test_caddy.py test_compose.py test_photon.py -v` → FAIL.
- [ ] **Step 3:** Implement. If Caddy prints anything request-related on stderr by default (for example on upstream errors), add a global `log default { output discard }` override for HTTP error logs, keep runtime/TLS logs, and keep the test.
- [ ] **Step 4:** Same command → PASS.
- [ ] **Step 5: [real host]** `docker compose -f bundle/docker-compose.yml build` succeeds for `router`, `photon`, `builder`, `hub`; add as an unchecked item in `bundle/VERIFY.md`.
- [ ] **Step 6:** Commit `bundle: service images, Caddy and compose file`.

---

### Task 10: Setup script, map tiles, search import, docs

**Files:**
- Create: `bundle/setup.sh`, `bundle/tiles/Dockerfile`, `bundle/tiles/build.sh`, `bundle/www-template/style.json`, `bundle/README.md`, `bundle/VERIFY.md`, `bundle/tests/test_setup_sh.py`
- Modify: `bundle/builder/privatenav_setup/__main__.py` (stages `download`, `finalize`, `www`), `bundle/docker-compose.yml` (`tiles` service), root `README` if one exists (link to `bundle/README.md`)
- Test: `bundle/tests/test_setup_sh.py`

**Interfaces:**
- Consumes: Tasks 6, 7, 9.
- Produces:
  - `setup.sh [--refresh] [--config private-nav.toml]`, bash with `set -euo pipefail`. Stages, each printed as `==> <stage>` with elapsed seconds, each skipped when its marker `data/.done-<stage>` exists (unless `--refresh`, which builds into `data/next/` and swaps `data/next` → `data` at the end, keeping `data/previous` until the next refresh):
    1. `prepare`: `docker compose --profile setup run --rm builder prepare --config /config.toml --data /data` (validates config first: a bad config stops here, before any download).
    2. `download`: builder `download` stage fetches `pbf`, `md5`, `poly` from `urls.json`, verifies MD5, writes `data/extract.osm.pbf`.
    3. `routing`: builder `routing` stage (Task 7) → `data/valhalla/`, `data/segments.csv`, `data/www/segments/<version>/`.
    4. `tiles`: `docker compose --profile setup run --rm tiles` → `data/www/tiles/<state>.pmtiles`.
    5. `www`: builder `www` stage: fills `www-template/style.json` placeholders, downloads `basemaps-assets` at the pinned SHA (zip, SHA-256 checked) into `data/www/tiles/{fonts,sprites}`.
    6. `search`: `docker compose --profile setup up -d nominatim`, wait until its import finishes (poll `docker compose exec nominatim` health / `nominatim admin --check-database` exit 0, max 6 h, print progress dots), `docker compose --profile setup run --rm photon-import`, then `docker compose --profile setup rm -sfv nominatim` and `docker volume rm` its DB volume.
    7. `finalize`: builder `finalize` writes `data/build.json`, `data/hub/hub.toml`, `.env`.
    Ends by printing `Setup done. Start the server with: docker compose up -d` and the status URL.
  - `tiles/Dockerfile`: multi-stage `maven:3-eclipse-temurin-21` builds `protomaps/basemaps` `tiles/` at the pinned commit (`mvn -q package -DskipTests`), runtime `eclipse-temurin:21-jre`. `tiles/build.sh`: `java -Xmx${TILES_HEAP:-3g} -jar basemap.jar --osm_path=/data/extract.osm.pbf --output=/data/www/tiles/${STATE}.pmtiles --download --force` (the `--download` fetches Natural Earth and water polygons).
  - `www-template/style.json`: generated once with `npx @protomaps/basemaps@<pinned> ` style generator (light, `en`), committed; `sources.protomaps.url = "{TILES_URL}"`, `glyphs = "{ASSETS_URL}/fonts/{fontstack}/{range}.pbf"`, `sprite = "{ASSETS_URL}/sprites/v4/light"`; attribution includes "© OpenStreetMap contributors". Record the generator command and version in `bundle/README.md`.
  - `bundle/README.md`: the host flow from the design ("Setup as the host experiences it"), VPS size, what each stage downloads and from where, how to refresh, how to read `/status`, the privacy section (what the server sees, which containers have logs off and why), the Plan 3 contract (date_time type 0, exclude_polygons, segment tiles version), licenses and attribution.
  - `bundle/VERIFY.md`: unchecked **[real host]** list: image builds; Georgia download + MD5; Georgia routing build time/RAM; segment index time and largest segment tile size; Planetiler tile build; style renders in MapLibre with local fonts/sprites; Nominatim → Photon import time/RAM and `/search/api?q=Atlanta` works; Let's Encrypt certificate issued; 511GA live response parses (field names); a speed report through Caddy changes a Georgia route ETA; container logs (`docker compose logs`) contain no IPs/coordinates after a test drive.

- [ ] **Step 1: Write the failing tests** (`test_setup_sh.py`: a fake `docker` script on `PATH` that appends its argv to a log file and creates the files each stage is expected to create)

```python
def test_stage_order(tmp_bundle): run_setup(tmp_bundle); assert stages_run(tmp_bundle) == ["prepare", "download", "routing", "tiles", "www", "search", "finalize"]
def test_rerun_skips_done_stages(tmp_bundle): run_setup(tmp_bundle); clear_log(tmp_bundle); run_setup(tmp_bundle); assert stages_run(tmp_bundle) == []
def test_bad_config_stops_before_download(tmp_bundle): make_prepare_fail(tmp_bundle); r = run_setup(tmp_bundle, check=False); assert r.returncode != 0 and stages_run(tmp_bundle) == ["prepare"]
def test_search_stage_removes_nominatim(tmp_bundle): run_setup(tmp_bundle); assert any("rm" in c and "nominatim" in c for c in docker_calls(tmp_bundle))
def test_refresh_swaps_atomically(tmp_bundle): run_setup(tmp_bundle); run_setup(tmp_bundle, "--refresh"); assert (tmp_bundle / "data/previous").is_dir() and not (tmp_bundle / "data/next").exists()
def test_shellcheck_clean(): subprocess.run(["bash", "-n", str(BUNDLE / "setup.sh")], check=True)  # plus shellcheck if installed
```
Also `test_www_stage_fills_style`: run `python -m privatenav_setup www` against a local fixture assets zip (via an override env `ASSETS_ZIP=<path>`) → `data/www/tiles/style.json` has no `{TILES_URL}` left and its source URL is `pmtiles://https://nav.example.org/tiles/georgia.pmtiles`.

- [ ] **Step 2:** `.venv/bin/pytest test_setup_sh.py -v` → FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Full suite: `cargo test -p hub && cargo clippy -p hub -- -D warnings && (cd bundle/tests && .venv/bin/pytest -v)` → all PASS (`test_photon.py` may be deselected with `-m "not slow"` only if the jar download fails; say so in the hand-off).
- [ ] **Step 5: [real host]** Run the whole flow for Georgia on a VPS and work through `bundle/VERIFY.md`; record measured times and sizes in it. Not done in this container.
- [ ] **Step 6:** Commit `bundle: setup script, tiles and search stages, docs`.
