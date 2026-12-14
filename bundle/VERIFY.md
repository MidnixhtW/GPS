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
- [ ] **[real host]** `tiles`: Planetiler accepts `--download_dir` and `--tmpdir` as used in `tiles/build.sh`; Natural Earth and water polygons download; build time, peak RAM, `georgia.pmtiles` size. `TILES_HEAP=3g` is enough.
- [ ] **[real host]** `www`: the basemaps-assets zip from GitHub extracts and matches `ASSETS_TREE_SHA256` (the hash was computed from a git clone at the pinned commit, not from the zip).
- [ ] **[real host]** The style renders in MapLibre (web or native) with the local fonts and sprites; labels show; the attribution is visible.
- [ ] **[real host]** `search`: `mediagis/nominatim:5.1` keeps its database at `/var/lib/postgresql/16/main` (the volume path in `docker-compose.yml`), and `sudo -u nominatim nominatim admin --check-database --project-dir /nominatim` inside it exits 0 only once the import has finished (this is what `setup.sh` polls). Record Nominatim import time and peak RAM.
- [ ] **[real host]** `photon-import` connects to Nominatim with the generated password and the flags in `photon/import.sh` (`-host`, `-database nominatim`, `-user nominatim`); record time and `data/photon` size. Afterwards the `nominatim` container and the `private-nav_nominatim_db` volume are gone (`docker volume ls`).
- [ ] **[real host]** `finalize` chowns `data/valhalla/traffic.tar` to uid 10001 so the hub can write it; `/status` shows the traffic writer on.
- [ ] **[real host]** `./setup.sh --refresh` while the server runs: the old build ends up in `data/previous/`, and `docker compose up -d --force-recreate` loads the new one (new `map_data.version` in `/.well-known/private-nav`).

## Running server

- [ ] **[real host]** Let's Encrypt issues a certificate for the domain (with and without `acme_email`).
- [ ] **[real host]** `https://<domain>/search/api?q=Atlanta` returns results; `/search/reverse?lat=33.75&lon=-84.39` returns an address.
- [ ] **[real host]** Valhalla (router, read-only mount) picks up speeds the hub writes into `traffic.tar`: a speed report sent three times through Caddy (`POST /v1/speeds`) changes a Georgia route's ETA within ~2 minutes, with `"date_time": {"type": 0}`. Check whether long routes use shortcut edges that ignore live speeds.
- [ ] **[real host]** 511GA: with a real developer key, the live response parses (field names `EventType`, `EventSubType`, `Latitude`, `Longitude`, `IsFullClosure`) and `/status` shows the feed's incident count.
- [ ] **[real host]** After a test drive (routes, searches, reports), `docker compose logs` contains no client IP, coordinate, search text or request URL with parameters.
- [ ] **[real host]** Client aborts: from a phone (HTTP/2 over TLS), start long route requests and type-ahead searches and cancel them mid-flight (toggle flight mode, kill the app, type fast so stale searches are cancelled); also open a TLS connection and drop it during the handshake (`openssl s_client -connect <domain>:443` then Ctrl-C). Then `docker compose logs caddy | grep -E 'remote_ip|client_ip|uri|/routing|/search|lat'` prints nothing.
- [ ] **[real host]** Server size in README.md: replace the estimate with measured setup and running RAM/disk.
