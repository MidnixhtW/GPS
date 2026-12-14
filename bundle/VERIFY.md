# Real-host checks

These steps cannot run in the build container (no Docker daemon with registry
access, no route to Geofabrik, 511GA, Let's Encrypt or repo.osgeo.org). Work
through them on the first real host (Georgia) and record measured times and
sizes here. Nothing below has been checked yet.

## Images

- [ ] **[real host]** `docker compose --profile setup build` succeeds for `hub`, `router`, `photon`, `builder` and `tiles`. The `tiles` build needs Maven Central and repo.osgeo.org (unreachable from the build container, so the basemaps jar was never built here); the jar name `target/protomaps-basemap-HEAD-with-deps.jar` comes from the pinned `pom.xml`.
- [ ] **[real host]** The router and photon health checks turn healthy (photon's check uses `wget`; confirm the Temurin image has it, otherwise switch to a `java`-free probe).
- [ ] **[real host]** Photon runs as uid 10003 against `data/photon` after `photon-import` chowns it; it starts without needing anything else writable.

## Setup stages

- [ ] **[real host]** `download`: Georgia `.osm.pbf`, `.md5`, `.poly` fetched from Geofabrik and the MD5 matches. Record size and time.
- [ ] **[real host]** `routing`: Valhalla build time and peak RAM for Georgia; segment index time; number of segments; size of `segments.csv`; size of the largest segment tile (`.json` and `.json.gz`, expected a few hundred KB gzipped in Atlanta).
- [ ] **[real host]** `tiles`: Planetiler accepts `--download_dir` and `--tmpdir` as used in `tiles/build.sh`; Natural Earth and water polygons download; build time, peak RAM, `georgia.pmtiles` size. The default `tiles_heap` (3g) is enough.
- [ ] **[real host]** `www`: the basemaps-assets zip from GitHub extracts and matches `ASSETS_TREE_SHA256` (the hash was computed from a git clone at the pinned commit, not from the zip).
- [ ] **[real host]** The style renders in MapLibre (web or native) with the local fonts and sprites; labels show; the attribution is visible.
- [ ] **[real host]** `search`: `mediagis/nominatim:5.1` keeps its database at `/var/lib/postgresql/16/main` (the volume path in `docker-compose.yml`), and `sudo -u nominatim nominatim admin --check-database --project-dir /nominatim` inside it exits 0 only once the import has finished (this is what `setup.sh` polls). Record Nominatim import time and peak RAM.
- [ ] **[real host]** `photon-import` connects to Nominatim with the generated password and the flags in `photon/import.sh` (`-host`, `-database nominatim`, `-user nominatim`); record time and `data/photon` size. Afterwards the `nominatim` container and the `private-nav_nominatim_db` volume are gone (`docker volume ls`).
- [ ] **[real host]** `finalize` chowns `data/valhalla/traffic.tar` to uid 10001 so the hub can write it; `/status` shows the traffic writer on.
- [ ] **[real host]** `./setup.sh --refresh` while the server runs: the old build ends up in `data/previous/`, and `docker compose up -d --force-recreate` loads the new one (new `map_data.version` in `/.well-known/private-nav`).
- [ ] **[real host]** As a non-root user in the `docker` group: `./setup.sh`, then `./setup.sh --refresh` twice (so `data/previous` is replaced), then `docker compose up -d --force-recreate`; all succeed with root-owned build files. Interrupt one refresh during the swap (`docker kill` the builder container while `==> swap` runs), re-run `./setup.sh --refresh`, and check both builds survived. With `sudo ./setup.sh`, `.env` is owned by the sudo-calling user.
- [ ] **[real host]** Ctrl-C during the `search` stage: `docker ps` shows no `nominatim` container and `docker volume ls` no `private-nav_nominatim_db` afterwards.
- [ ] **[real host]** `docker compose stop hub` clears live speeds: before stopping, a route over a reported segment is slow; after, it is back to normal without touching the router. `docker compose run --rm --no-deps hub --clear-traffic /data/valhalla/traffic.tar` works with the hardened compose file.

## Running server

- [ ] **[real host]** Let's Encrypt issues a certificate for the domain (with and without `acme_email`).
- [ ] **[real host]** `https://<domain>/search/api?q=Atlanta` returns results; `/search/reverse?lat=33.75&lon=-84.39` returns an address.
- [ ] **[real host]** POI search (Nominatim `IMPORT_STYLE: full`): `/search/api?q=Piedmont%20Hospital` and `/search/api?q=Hartsfield-Jackson%20Airport` return those places. Record Nominatim database size and peak RAM with `full`, and `data/photon` size.
- [ ] **[real host]** Photon/OpenSearch writes no log files: after some searches, `find data/photon -name '*.log*'` is empty (the jar bundles OpenSearch's `log4j2.properties`).
- [ ] **[real host]** Hardened containers start: caddy, hub, router and photon run with `read_only: true`, `cap_drop: [ALL]` (caddy keeps `NET_BIND_SERVICE`) and `no-new-privileges`; `docker compose ps` shows all healthy. If one fails on a read-only path, add a `tmpfs` for that path rather than dropping `read_only`.
- [ ] **[real host]** Log rotation: `docker inspect private-nav-caddy-1 --format '{{.HostConfig.LogConfig}}'` shows json-file with max-size 10m, max-file 3.
- [ ] **[real host]** Key file permissions: `ls -l data/hub/hub.toml` shows `-rw-r----- root 10001`; the hub starts and reads it; `docker compose exec router ls /data` lists only `valhalla`.
- [ ] **[real host]** `[memory]` heap sizes in `private-nav.toml` reach the containers (`docker compose exec photon sh -c 'ps aux | grep Xmx'`).
- [ ] **[real host]** Valhalla (router, read-only mount) picks up speeds the hub writes into `traffic.tar`: a speed report sent three times through Caddy (`POST /v1/speeds`) changes a Georgia route's ETA within ~2 minutes, with `"date_time": {"type": 0}`. Check whether long routes use shortcut edges that ignore live speeds.
- [ ] **[real host]** 511GA: with a real developer key, the live response parses (field names `EventType`, `EventSubType`, `Latitude`, `Longitude`, `IsFullClosure`) and `/status` shows the feed's incident count.
- [ ] **[real host]** After a test drive (routes, searches, reports), `docker compose logs` contains no client IP, coordinate, search text or request URL with parameters.
- [ ] **[real host]** Client aborts: from a phone (HTTP/2 over TLS), start long route requests and type-ahead searches and cancel them mid-flight (toggle flight mode, kill the app, type fast so stale searches are cancelled); also open a TLS connection and drop it during the handshake (`openssl s_client -connect <domain>:443` then Ctrl-C). Then `docker compose logs caddy | grep -E 'remote_ip|client_ip|uri|/routing|/search|lat'` prints nothing.
- [ ] **[real host]** Segment keys: after `./setup.sh` (or `--refresh` on a server built before v2), `head -1 data/valhalla/segments.csv` has the `key` column, every row has a 16-hex key, and a segment tile (`/segments/<version>/12/<x>/<y>.json`) has `"k"` on each item. The same Georgia road in the pack's `segments.csv` and in this index has the same key (pick three: a motorway, a residential street, a one-way).
- [ ] **[real host]** Speeds from both apps count together: a v2 phone (key) and a v1.1 phone (`way_id`, `index`) on the same road piece raise one segment's report count on `/status.json`.
- [ ] **[real host]** Mixed fleet with pack lists (final review I2): with `[packs]` loaded, `curl 'https://<domain>/v1/speeds?tile=12/<x>/<y>'` for a tile with a pack-only segment lists it with `"way_id": 0, "index": 0`, and a v1.1 phone shows traffic colors in that tile (one undecodable row would have lost the whole tile).
- [ ] **[real host]** With the owner's real pack key in `hub-only/pack-public-key.json`: `pack_mirror = true` copies the catalog and packs into `./pack-mirror` (every hash and signature checked), `https://<domain>/packs/catalog.json` serves it, server info lists `services.packs`, and a phone with "{server}'s copy" as its download source installs Georgia from it. With the placeholder key, setup stops at once with the message naming the signing key.
- [ ] **[real host]** Server size in README.md: replace the estimate with measured setup and running RAM/disk.
