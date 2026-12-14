# Private Nav

Turn-by-turn GPS for Android that doesn't track you. Version 2.0.0 is offline-first: the map, search and
directions run on the phone from a downloaded map pack (one US state), so nobody sees where you search or drive.
Hazard reports and live traffic are optional and come from a hub you choose.

| Part | What it is | Start here |
|---|---|---|
| `android/` | The app (Kotlin, Compose, Ferrostar, MapLibre, Valhalla on the phone) | `android/README.md` |
| `packs/` | The map pack format shared by the pipeline and the app | `packs/README.md` |
| `tools/` | Pack release tools: signing key, signing, catalog, mirror, `.pnpack` | `tools/README.md` |
| `bundle/` | The full server (tiles, routing, search, hub) for one state, and the tiny hub-only server | `bundle/README.md`, `bundle/hub-only/README.md` |
| `hub/` | The reports and speeds server (Rust) | `hub/README.md` |
| `servers/` | The community server list the app ships with | `servers/community.json` |
| `docs/` | Specs, plans, design and decisions | below |

## What leaves the phone

- **Nothing**, for a map installed and no hub saved, except the map download itself and update checks the user
  starts (or turns on: "Check automatically" is off by default).
- **The download source** (GitHub by default, or a mirror or a hub's copy the user picks) sees the phone's internet
  address, which map, and when. The app says so before the first contact. "Import a map file" avoids it entirely.
- **A hub**, if the user adds one: the reports they send, their votes, the zoom-12 map squares they look at on the
  map (for the reports and traffic on them), zoom-12 squares around their route plus random ones, and (if sharing is
  on) anonymous road speeds. Never searches or routes.
- **A full server**, if saved: only trips outside the phone's maps, and a search only when the user taps
  "Search {server} instead". Without a map pack the app works exactly as v1.1 did, with one server.

The in-app "What We Send" screen lists exactly this for the user's own setup.

## Docs

- Product spec: `docs/superpowers/specs/2026-12-14-private-nav-design.md` (v1) and
  `docs/superpowers/specs/2026-12-14-v2-offline-first-design.md` (v2).
- App design: `docs/design/2026-12-14-app-ux-design.md`, mockup in `docs/design/app-mockup/`.
- Decisions taken by the owner's stand-in: `docs/decisions/owner-proxy-log.md`.
- Device and real-host checks still to run: `android/VERIFY-v2.md`, `bundle/VERIFY.md`.

## Still with the owner

- Approve the privacy amendment in v2 spec §8.1 (the download source is a new network peer).
- Make the real pack signing key offline (`tools/pack-key.sh new`) and paste its public half into the app and hub.
- Publish pack releases (ODbL for the map data, GitHub's terms for release assets) and run the pack workflow for the
  first time.

## Licenses

App GPL-3.0, hub AGPL-3.0-only, map data © OpenStreetMap contributors (ODbL). See each part's README.
