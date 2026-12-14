# Private Nav hub-only server

A tiny server for hazard reports and shared speeds (spec §7.1, "Tiny hub").
Phones that carry an offline map pack route, search and draw the map on
their own; they only need a hub for live reports and traffic. This bundle is
Caddy and the hub: no Valhalla, Photon, Nominatim or map build.

Target: 256 MB RAM, 1 vCPU, 2 GB disk (the hub is held to 256 MB). With
`mirror = true` it also needs room for every pack in the catalog.

### Memory

The hub's biggest use is the segment index. Measured with a synthetic
Georgia-size list (1,000,000 rows, 61 MB of text; `cargo test --release
--test index_memory -- --nocapture` in `hub/`): the index takes 33 MB; a
refresh that finds a new pack version streams it to disk, checks it (27 MB
at most, no index built) and builds the new two-version index (34 MB, 71 MB
at its peak) while the current one still serves, so about 105 MB of heap at
the worst moment, and 133 MB peak resident for the whole test process. A
refresh that finds nothing new builds nothing. `mem_limit: 256m` leaves
about twice that as headroom for the runtime, reports and live speeds; the
test fails if the refresh peak passes 130 MB.

## Setup

Needs Docker with the compose plugin, `curl`, `python3` (3.11 or newer) and
OpenSSL 3 (`openssl version`) on the server, and a domain name pointing at it
(ports 80 and 443 open).

1. `cp hub-only.example.toml hub-only.toml` and edit it: `name`, `domain`,
   and `pack`, the map pack whose area this hub covers (for example
   `georgia`).
2. `./setup.sh`. It downloads the signed pack catalog and the pack's signed
   manifest, checks both signatures with `tools/pack-key.sh verify` against
   the public key in `pack-public-key.json`, and writes `data/hub/hub.toml`:
   the hub's coverage is the pack's coverage from the verified manifest, and
   its `[packs]` block points at the same catalog, so the hub loads that
   pack's segment lists (and refreshes them daily) and knows the segment keys
   phones send. Nothing is written when a signature does not verify.
3. `docker compose up -d`, then check `https://<domain>/status`.

Re-run `./setup.sh` after editing `hub-only.toml`, then
`docker compose up -d --force-recreate`.

Until the project owner's pack signing key exists, `pack-public-key.json` is
a placeholder that verifies nothing and `setup.sh` stops with "no pack
signing key yet". The real key comes with a later release of this bundle.
`PN_PACK_PUBKEY` (another key file) exists for the automated tests only.

## Optional pack mirror

With `mirror = true`, every `./setup.sh` run copies the catalog and every pack
it lists into `./pack-mirror` (`tools/mirror-packs.sh`: every file is checked
against its manifest, the copied catalog's signature is checked again, and a
failed copy keeps the previous one). Caddy serves it under `/packs/`, and
server info advertises `services.packs`
(`https://<domain>/packs/packs/catalog.json`), so phones can download maps
from this server instead of GitHub. Phones verify every pack's signature
themselves. Run `./setup.sh` daily from cron to keep the copy current.

## Privacy

The same rules as the full bundle (`../README.md`, Privacy):

- **Caddy** writes no access log; the per-request error log, handler logs
  and Go's HTTP server log are excluded (their entries carry the client
  address and the request URI). Mirror downloads are not logged either.
- **hub** never logs client addresses, coordinates or request URLs.
  Catalog refresh failures are one line without the URL.
- Both run read-only, with every capability dropped (Caddy keeps only
  `NET_BIND_SERVICE`), `no-new-privileges`, and rotated logs (3 x 10 MB).
- Only Caddy publishes ports, and only these paths reach anything:
  `/.well-known/private-nav`, `/v1/*`, `/status`, `/status.json` (hub) and
  static `/packs/*` (the mirror, empty unless `mirror = true`). Everything
  else is a 404.

The hub contacts GitHub (the catalog host) once a day for the segment
lists, and `setup.sh` contacts it while setting up: GitHub sees this
server's address, never a phone's.
