# Private Nav: Design

*Working name. Status: approved by the user. Date: 2026-12-14.*

## Intent

Most navigation apps track where you go. This project is an open-source, Waze-style navigation app that doesn't. It gives turn-by-turn driving directions, hazard reports from other drivers, and live traffic, without accounts, ads, analytics, or any record of anyone's trips.

The server side is software anyone can host, for their own city or region, in the same spirit as a Mastodon or Matrix server. The app can be pointed at any server. No company sits in the middle, and no single server ever sees everyone.

## Goals

- Turn-by-turn driving navigation with voice guidance, rerouting, and lane/exit info where the map has it.
- Hazard reports: crash, police, hazard on road, road closed, construction, stalled vehicle. One tap to report, quick "still there?" confirmations from drivers who pass it.
- Live traffic from two sources: anonymous speed reports from app users, and open government incident feeds wherever they exist.
- Routing that avoids closures and slow roads using that live data.
- Android first. iOS and web share the same navigation core and server, and follow.
- A server bundle a non-expert can run with one `docker compose up` for their region.

## Non-goals (v1)

- Walking, cycling, transit. (The routing engine supports them; they can come later.)
- Social features, profiles, points, leaderboards, friends.
- Offline map downloads. (Wanted later: it removes even map-tile requests.) (done in v2, see the v2 spec: `2026-12-14-v2-offline-first-design.md`)
- Server-to-server federation (servers sharing reports with each other).
- Languages other than English.

## Anti-goals: it fails if any of these happen, even if it works

- A server, or anyone watching it, can reconstruct a user's trip, home, or routine.
- The app needs an account, a phone number, or an email.
- The app contacts any third party: no Google Play Services location APIs, no Firebase, no crash reporting, no analytics SDK, no ElevenLabs at runtime.
- Self-hosting needs a sysadmin.

## Threat model (decided by the user)

**v1 trusts the server operator** to run the hub as shipped, with logging off. The server necessarily sees route requests (origin and destination), searches, and map tiles, and an operator who modified the code could log them. The app states this plainly on the what-we-send screen. Protection from the operator itself (optional Tor / Oblivious HTTP relay, then offline maps and on-device search) is the first priority after v1.

## Privacy rules (binding on every part)

1. **No identity.** No accounts, device IDs, advertising IDs, or install IDs, ever sent anywhere.
2. **No trips.** The phone computes routes by asking the routing server for origin → destination, which it must. Beyond that, nothing ties requests together: no session tokens or cookies.
3. **Area, not route, for reports.** The app fetches reports by fixed map tiles (zoom-12 grid), never by route shape. It fetches the tiles along the route plus a few random extra tiles nearby, so the set of tiles requested does not trace the route.
4. **Reports are minimal and short-lived.** A report = type + location (rounded to ~10 m) + time (rounded to the minute). Nothing else. Each expires 2 hours after its last confirmation (4 hours for closures and construction). Expired reports are deleted, not archived.
5. **Speed reports can't be linked.** While driving, the phone sends `(road segment, speed, time bucket)` items, where a segment is an OSM way section. Each item goes in its own request (never batched, so no request carries a piece of a trip), sent with a random delay of 30 s to 5 min after the phone passes the segment, and never include the first or last 500 m of a trip (so they don't reveal home or destination). The server publishes a segment's speed only when at least 3 separate reports exist in the last 15 minutes, and keeps only the running average, not the individual reports.
6. **No IP logging.** The server keeps no access logs by default. Anti-spam rate limiting uses IP addresses only in memory, salted with a key that changes every hour, never written to disk.
7. **Transparency.** The app shows a plain-language screen listing exactly what it sends and to which server.

## Approaches considered

| Approach | Trade-off |
|---|---|
| **A. Ferrostar + MapLibre + Valhalla, with our own app and server (chosen)** | More initial work than a fork. But Ferrostar's navigation core is Rust and ships for Android, iOS and web, so it's written once. Valhalla takes live traffic natively. We design reporting the way we want. |
| B. Fork Organic Maps / CoMaps | Fastest to a polished Android app. But the C++ core doesn't reach the web, and bolting a reports system and live traffic into it fights its offline-first design. |
| C. Fork OsmAnd | Most features. GPL, huge codebase, heavy UI, and the same retrofit problem as B. |

Chosen: **A**, because the user wants Android, iOS and web from one base, and wants hazard reports and traffic, which A supports most directly.

## Architecture

### The server bundle ("hub"), one `docker-compose.yml`

| Service | Job | Choice |
|---|---|---|
| **hub** | Reports, speed averaging, government feed import, feeding traffic to the router, serving server info | Our code. Rust (axum). SQLite. Single small binary. |
| **router** | Routes, turn-by-turn instructions, rerouting | Valhalla, built from the region's OSM extract. Reads live traffic from the file the hub writes; honors closures. |
| **tiles** | Map display | A Protomaps PMTiles file for the region, served as static files. |
| **search** | Address and place search | Photon (OSM-based geocoder). |
| **proxy** | HTTPS, one public address | Caddy, with access logs off. |

Setup for a host: edit one config file (region name, OSM extract URL, which government feeds to enable plus any feed API keys), run `docker compose up`. A setup script downloads the region's map data and builds the routing and tile files.

**Server info endpoint:** `GET /.well-known/private-nav` returns the server's name, the area it covers (a polygon), its privacy settings, and its service URLs. The app uses this to check a server and show what it covers.

### Live traffic flow

1. Users' anonymous speed reports and government incidents arrive at the hub.
2. Every 2 minutes the hub writes current speeds into Valhalla's live-traffic file, which Valhalla reads without restarting.
3. Closures (user-confirmed or government) are sent along with route requests as areas to avoid, so routes skip them right away.
4. While navigating, the app checks its route against new reports and traffic every few minutes and offers a faster route when one exists.

### Government feed adapters (in the hub)

Each adapter turns a feed into the hub's report format, labeled "official" in the app and never merged with user data.

- **US:** WZDx work-zone feeds (open standard, many states). State 511 incident feeds, which differ by state; adapters are added state by state and some need a free API key, which the host enters.
- **Europe:** DATEX II national access points.
- Adapters are plug-ins with one shared interface, so contributors can add a region without touching the core.

### The app

**Android (first):** Kotlin + Jetpack Compose, Ferrostar's Android SDK, MapLibre Android. Uses Android's own location provider (`LocationManager`), not Google Play Services, so it runs on de-Googled phones and can ship on F-Droid.

Screens:
- **Map:** search bar, current location, report icons, traffic colors on roads.
- **Route preview:** route(s) with time, incidents along the way, Go button.
- **Navigating:** next turn, lane guidance, distance, ETA, speed. A large **Report** button opens six big icons; one tap reports at your current position. Approaching a report: "Crash reported ahead. Still there?" with Yes / Gone buttons, voice-announced, answerable with one tap.
- **Settings:** server (pick from a community list or type an address), voice, units, what-we-send screen.

**Community server list:** a plain file in the project's own repository, bundled into each app release. The app never downloads it separately, so choosing a server contacts no one but that server.

**Leaving a server's area:** the app does not switch servers on its own (that would tell each server where you are). When a route leaves the server's coverage, route preview says so. Navigation continues on the route already computed, since turn-by-turn runs on the phone, but reports, traffic and rerouting stop outside the area. A user can add a second server manually.

**iOS (later):** Swift + SwiftUI, Ferrostar's iOS SDK, MapLibre iOS. Same server, same rules.

**Web (later):** Ferrostar's web components + MapLibre GL JS. First version: plan routes, view reports and traffic. Live navigation in the browser after that.

### Voice guidance

Voice prompts are **pre-recorded once**, using existing voices from the ElevenLabs voice library (no custom or cloned voices), and **bundled inside the app as audio files**. The app never contacts ElevenLabs or any other service to speak.

The app assembles prompts from clips: maneuvers ("turn left", "keep right", "take the exit", "at the roundabout, take the third exit"), distances ("in 500 feet", "in a quarter mile", "in 2 kilometers"), arrivals, reroutes, and hazard alerts ("police reported ahead"). Clip list, naming, and a script to regenerate them live in the repo, so a contributor with their own ElevenLabs access can add a voice or language.

**No street names in v1 (decided by the user).** Prompts are distance + maneuver only ("In 500 feet, turn left"), all in the ElevenLabs voice. Reading street names with the phone's offline text-to-speech is a possible later setting.

**License check needed:** before shipping clips, confirm ElevenLabs' terms allow redistributing generated audio inside an open-source app (this normally requires a paid plan, and the free plan requires attribution).
Done 2026-12-14: the owner recorded the v1 clips under a paid ElevenLabs plan (Creator), which grants commercial use. The audio is not under the code license; see `android/voice/README.md`.

## Anti-abuse (without identity)

- Hub-side rate limits per salted, hourly-rotating IP hash, in memory only.
- A report is shown to other drivers once it gets a second report or a confirmation within 10 minutes. Exception: a reporter's own report shows on their own screen right away.
- "Gone" votes remove a report after 2 more "gone" than "still there".
- Speed reports outside physical limits for that road (e.g. 250 km/h on a residential road) are dropped. There is no cross-segment check, because reports are never linked.
- Known v1 limit: one determined phone can resend a fake report or speed and pass the thresholds, since the hub can't tell phones apart. Accepted for v1; the gone/still-there votes and expiry limit the damage. Privacy Pass-style tokens fix this later.
- Stronger anonymous anti-spam tokens (Privacy Pass) are a later option.

## Constraints

- The app must work with Google Play Services absent.
- The hub must run on a small VPS (2 vCPU, 4–8 GB RAM for a metro area or small state). Valhalla's build is the heaviest step.
- All map data from OpenStreetMap (ODbL), with attribution shown in the app.
- This cloud workspace can't reach Google's Android SDK download host or Geofabrik's map downloads. Android builds and full map-data builds happen on the developer's computer, or after network access is granted.

## Calls made by the designer (the user can change these)

- Hub language Rust; storage SQLite.
- One speed item per request, no batching.
- No automatic server switching; bundled community list.
- Spoofing by a single phone accepted as a v1 limit.
- PMTiles for maps, Photon for search, Caddy as proxy.
- Expiry times, the 3-report threshold, the 500 m trip-end trimming, the zoom-12 tile grid.
- English only, US + EU feeds first.
- Project license: AGPL-3.0 for the hub (hosted modifications stay open), GPL-3.0 for the apps.
- Working name "Private Nav" until the user picks one.

## Open questions for the user

- Project name (working name used until then).

## Left to the builder

Code structure, API shapes beyond the rules above, the exact clip list, UI visual design within the screen list above, test strategy, CI, and the order of work within Android-first.
