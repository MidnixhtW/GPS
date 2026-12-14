# GPS Navigation Feature Survey for Private Nav

*Date: 2026-12-14. Method note: this is a survey from the researcher's knowledge of public product documentation and release notes, not a live web crawl (the workspace network is restricted). Sources are named where known; treat version-specific claims as "check before building".*

Apps surveyed: Waze, Google Maps, Apple Maps, HERE WeGo, Sygic, TomTom GO, Magic Earth, OsmAnd, Organic Maps / CoMaps, Petal Maps, Yandex Navigator, CoPilot, Scout/Telenav, and the open-source Ferrostar, Headway and Cardinal Maps.

Verdict key: **FITS** (runs on the phone, or only anonymous unlinkable data), **FITS WITH CHANGES** (the change is stated), **CONFLICTS** (breaks a privacy rule or anti-goal in `docs/superpowers/specs/2026-12-14-private-nav-design.md`).

## Top 15 features to add, ranked

Ranking weighs driver value, privacy fit, and effort. Effort: S under 1 week, M 1-4 weeks, L over 4 weeks.

| # | Feature | Inspired by | Privacy approach | Effort | Release |
|---|---|---|---|---|---|
| 1 | Speed limit display, speedometer, overspeed alert | Waze, Google Maps, OsmAnd | GPS speed and OSM `maxspeed` read on the phone; nothing sent | S | v1 |
| 2 | Lane guidance and junction views | Google Maps, HERE WeGo, TomTom GO, Sygic | Lane data comes from the route response (OSM lane tags); drawn on the phone | M | v1 (lanes), v1.x (junction images) |
| 3 | Saved places (Home, Work, favorites) on device only | Organic Maps, OsmAnd, Magic Earth | Local encrypted store; no sync, no cloud; export/import file | S | v1 |
| 4 | Avoid tolls, ferries, highways, unpaved | Google Maps, Waze, HERE WeGo | Route options sent with the route request; no extra data | S | v1 |
| 5 | Multi-stop routes | Google Maps, Waze, Organic Maps | Valhalla multi-location request; same single request as a normal route | M | v1 |
| 6 | Better rerouting (fast off-route detection, "faster route" offer, avoid-closure) | Waze, TomTom GO | Detection runs on the phone; re-request is the same origin to destination request | M | v1 |
| 7 | Dark mode and auto night | All apps | Sunrise/sunset computed on the phone (already in the UX design) | S | v1 |
| 8 | Accessibility (TalkBack, large targets, haptic turn cues, high contrast) | Apple Maps, Google Maps | On-device only | M | v1 |
| 9 | Hands-free reporting | Waze, Google Maps | Headset/volume-key/shortcut triggers the existing report; same minimal report, still with 5 s Undo | S | v1.x |
| 10 | Private ETA sharing via end-to-end encrypted link | Google Maps, Apple Maps, Waze | See details: key lives in the link fragment; hub stores ciphertext only; auto-expires | M | v1.x |
| 11 | Speed camera and red-light camera alerts | Waze, Sygic, TomTom GO, OsmAnd | OSM enforcement nodes shipped in the hub's map data; alerts computed on the phone; off by default where illegal | M | v1.x |
| 12 | Offline maps and offline routing | OsmAnd, Organic Maps, HERE WeGo, Magic Earth | Removes tile requests entirely; already the owner's first post-v1 priority with the relay | L | v1.x |
| 13 | Fuel and EV charging stops along the route | Google Maps, Apple Maps, HERE WeGo, TomTom GO | OSM POIs searched via the hub in the same coarse-tile style; no live prices, no accounts | M | v1.x |
| 14 | Parking near destination, and "remember where I parked" | Google Maps, Waze, Apple Maps | OSM parking POIs; saved parking spot stored on the phone only | S | v1.x |
| 15 | Android Auto / Android Automotive | Google Maps, Waze, Sygic | Car App Library on-device; separate build flavor; see caveats | L | later |

Also fitting but ranked below 15: heads-up display mode (S, v1.x), departure-time planning (M, later), weather and weather alerts on route (M, later), school-zone and time-based speed limits (S-M, later), HOV lane routing (M, later), offline voice commands (L, later), road-trip planning (M, later).

## Details

### 1. Speed limit, speedometer, overspeed alert (FITS, S, v1)
Waze, Google Maps, OsmAnd, Organic Maps and CoPilot show the limit sign and warn when exceeded. Source of limits: OSM `maxspeed` tags, returned by Valhalla with each route edge, so the phone never needs a lookup. Missing tags show no sign rather than a guess. The speedometer uses the phone's GPS speed. The alert is an on-screen colour change plus an optional tone (bundled clip; no new voice generation needed). Warn at limit plus a user-set margin.

### 2. Lane guidance and junction views (FITS, M, v1 / v1.x)
Google Maps, HERE WeGo, TomTom GO and Sygic draw the lanes to take and, on motorways, a picture of the junction. Lane arrows are already a spec goal "where the map has it"; Ferrostar and Valhalla expose lane info in maneuvers. Realistic junction pictures (TomTom/HERE style) need photo-style assets; a vector "simplified junction" drawn from lane data is the privacy-neutral version and can follow in v1.x.

### 3. Saved places on device (FITS, S, v1)
Organic Maps (bookmarks as KML), OsmAnd (favorites as GPX), Magic Earth. Store Home/Work/favorites in app-private storage; offer export/import of a file the user controls. No sync service. Do not keep recent-destination history unless the user turns it on (already decided: off by default).

### 4. Avoid tolls, ferries, highways, unpaved (FITS, S, v1)
Google Maps, Waze, HERE WeGo. Valhalla costing options (`use_tolls`, `use_ferry`, `use_highways`, `exclude_unpaved`) are plain request parameters. Toll prices are not available from OSM; show "toll road" only, not cost, in v1.

### 5. Multi-stop routes (FITS, M, v1)
Google Maps, Waze, Organic Maps, OsmAnd. Valhalla accepts several locations in one request. Privacy note: the server necessarily sees all stops in that one request, which is the same trust as origin and destination today. Provide reorder and "add stop along the way".

### 6. Rerouting quality (FITS, M, v1)
Waze and TomTom GO are the references: detect off-route within a second or two, reroute quickly, and offer a faster route with Keep / Switch (the owner already chose "offer, never auto-switch"). Detection is on the phone via Ferrostar. Re-requests carry only the current position to the destination, with no ties between requests. Honour new closures as avoid-areas. Add a test corpus of recorded GPS traces (synthetic, never real user data).

### 7. Dark mode and auto night (FITS, S, v1)
Universal. Already in the UX design (sunrise/sunset computed locally).

### 8. Accessibility (FITS, M, v1)
Apple Maps and Google Maps set the bar: TalkBack labels, large targets, high contrast, haptic cues for turns, voice announcements that do not depend on reading the screen. The UX design has an accessibility results section; promote the open items to v1 acceptance criteria.

### 9. Hands-free reporting (FITS, S, v1.x)
Waze lets drivers report by voice; Google Maps by Assistant. Private version without a voice assistant: a headset or media-button press or a steering-wheel button opens a pre-set report type with a spoken confirmation ("Hazard, sending in 5 seconds, say or press to cancel"). Keeps the 5 s Undo and the same minimal report. True spoken commands need offline speech recognition (see below).

### 10. Private ETA sharing (FITS WITH CHANGES, M, v1.x)
Google Maps "Share trip progress", Apple Maps "Share ETA", Waze "Send ETA" all rely on accounts or contacts. Change that keeps it private:
- The sender's phone creates a random key and a random link id. The key goes in the URL fragment (the part after `#`, never sent to a server).
- The phone uploads only ciphertext (ETA, current position rounded, destination optional) to the hub under the random id, over a normal request, at coarse intervals with jitter.
- The recipient opens the link in a browser or the app; their device decrypts it with the key from the fragment.
- The share auto-expires (for example on arrival or after 4 hours) and the hub deletes it. No contacts, no accounts, no push; the user sends the link by any app they choose.
- Caveats: the hub sees ciphertext sizes and timing and the sender's IP (not logged by default), so this extends the v1 trust-the-operator model; it must be opt-in per trip and listed on the what-we-send screen. A relay (post-v1) removes the IP exposure. This adds a new hub endpoint and a small web viewer, so it is a spec change that needs the real owner's sign-off.

### 11. Speed and red-light cameras (FITS WITH CHANGES, M, v1.x)
Waze, Sygic, TomTom GO and OsmAnd warn about cameras. Change: use OSM `enforcement=*` and `highway=speed_camera` nodes only (open data) plus the existing "police" report type; no paid camera database and no per-user data. Region gating: warning of fixed cameras is illegal or restricted in some countries (for example Germany, France, Switzerland); ship the feature off by default where the hub's config says so, and say this in the server setup file.

### 12. Offline maps (FITS, L, v1.x)
OsmAnd, Organic Maps, CoMaps, HERE WeGo, Magic Earth. Already named as the first priority after v1 along with the relay. Download the region's PMTiles plus a routing graph on the phone; offline search needs an on-device geocoder. Highest privacy value in the survey (the server stops seeing routes, searches and tiles), also the largest build.

### 13. Fuel and EV charging (FITS WITH CHANGES, M, v1.x)
Google Maps, Apple Maps (EV routing with charger stops), HERE WeGo, TomTom GO. Change: show OSM stations (`amenity=fuel`, `amenity=charging_station` with socket tags) only. Not included: live prices, availability or payment, which need commercial feeds or accounts. Optional later: anonymous price reports in the same style as hazard reports, rounded and expiring. EV range-aware multi-stop planning needs a per-vehicle profile stored on the phone only (an M-L addition; keep it later).

### 14. Parking (FITS, S, v1.x)
Google Maps and Waze show lots near the destination; Apple Maps and Google Maps remember where you parked. Change: OSM `amenity=parking` for "park near destination" (no live availability or prices) and a "Mark my parking spot" button that saves the position on the phone only. No automatic detection from the phone's sensors in the background, to avoid always-on location.

### 15. Android Auto (FITS WITH CHANGES, L, later)
Google Maps, Waze, Sygic, TomTom GO. The Android for Cars App Library renders a template UI from the phone, so our location and routing stay on the phone, but it requires the proprietary Android Auto host app and, for Play Store distribution, a Google category approval. Change: ship it as a separate opt-in build flavor, not in the default F-Droid build, and state in the app that the car host is Google's software. CarPlay is the iOS counterpart and follows the iOS app. This touches the "no third-party contact" anti-goal in spirit, so it needs the real owner's decision before building.

### Fitting features ranked below 15
- **Heads-up display mode (S, v1.x).** Waze, Google Maps, Sygic, HERE WeGo. Mirror-flipped high-contrast screen; purely on-device.
- **Departure-time planning (FITS WITH CHANGES, M, later).** Google Maps "leave at / arrive by", Waze planned drives. Valhalla supports `date_time`, but it needs typical speeds by hour of week. Change: the hub may publish coarse hour-of-week averages built from the same anonymous, k-anonymous (3-report) segment averages, with no per-user history; or use open historical datasets. No server-stored "planned drives".
- **Weather on route (FITS WITH CHANGES, M, later).** Google Maps, Apple Maps, Yandex. Change: the hub fetches open weather data (NWS or Open-Meteo style) for whole map tiles and serves it with the existing tile-grid fetch (never along route shape); severe-weather alerts are a natural official-feed adapter, like the government incident feeds.
- **School zones (FITS, S-M, later).** Waze and some Garmin units warn. Use OSM `amenity=school` areas and `maxspeed:conditional` time-based limits, labelled "may apply"; no commercial dataset.
- **HOV/HOT lanes (FITS WITH CHANGES, M, later).** Google Maps, Waze (carpool). Valhalla supports an HOV mode and OSM `hov=*` tags. Change: a local "I have passengers" toggle only; dynamic HOT toll prices are not available and are not collected.
- **Voice commands (FITS WITH CHANGES, L, later).** Google Assistant, Siri, Yandex Alice, Sygic. Android's stock recognizer often uses Google; change: use an on-device model (for example Vosk or whisper.cpp) with a small fixed command set, so no audio leaves the phone. Large because of model size and quality tuning.
- **Road-trip planning (FITS, M, later).** Google Maps lists, OsmAnd tracks, Organic Maps. Multi-day trips as local GPX/KML files the user manages, with import/export; no cloud trip library.

## CONFLICTS: features we skip, and why

| Feature | Seen in | Why it conflicts |
|---|---|---|
| Accounts, profiles, cross-device sync | Waze, Google Maps, Apple Maps, TomTom (MyDrive), Here, Telenav | Anti-goal: no account, phone number or email |
| Location/Timeline history, "frequent places", routine learning, predicted commute | Google Timeline, Apple Frequent Locations, Waze | Server-held or app-held trip history; rule 2 (no trips) |
| Friends' live locations, drive-with-friends, family circles with persistent sharing | Waze, Google Maps, Life360-style tools | Social graph plus identity; non-goal "no social". (The E2E expiring ETA link is the private substitute.) |
| Points, ranks, leaderboards, avatars, mood icons | Waze, Yandex | Non-goal; also identity linking |
| Ads, sponsored pins, promoted POIs, paid placements | Waze, Google Maps, Scout/Telenav | Anti-goal: no ads |
| Analytics, crash reporting, A/B testing | Nearly all | Anti-goal: no third-party contact, no analytics |
| Personalised ETA or "smart" routing from your history | Google Maps, Apple Maps | Needs per-user history |
| Cloud voice assistant integration (Assistant, Siri, Alice) | Google, Apple, Yandex | Sends voice and context to a third party |
| Carpool matching | Waze Carpool (discontinued in most markets) | Accounts, identity, payments |
| Driver scoring, insurance telematics, fleet tracking | Sygic, TomTom Telematics, Scout | Continuous trip recording sent to a company |
| Live commercial traffic feeds | Google, HERE, TomTom, INRIX | Third-party contact and data-licence terms; we use anonymous reports plus government feeds |
| Live parking, fuel prices, toll prices from commercial providers | Google Maps, Waze, Apple Maps, ParkWhiz-style | Third-party contact and usually accounts or API keys held by the app |
| Photo and dashcam upload, street-level imagery capture | Mapillary-linked apps, Yandex, Google Street View | Stored content tied to places and people |
| Cloud-hosted offline-map purchase and licence checks | Sygic, TomTom GO, CoPilot | Needs an account and licence server |
| Push notifications via Firebase/APNs for traffic or ETA alerts | Most | Third-party push service identifies the device (rule 1) |
| Always-on background location (auto-detect parking, drive detection) | Google Maps, Apple Maps, Waze | Continuous location; we use explicit, in-app actions only |

## Sources and where to check

Official feature pages and help centres of each app (for example Google Maps Help "Share trip progress", Waze "Report hazards by voice", Apple Maps "Share ETA", HERE WeGo "Offline maps", TomTom GO Navigation "Speed camera alerts", Sygic "Head-up display", OsmAnd documentation, Organic Maps and CoMaps repository READMEs), the Android for Cars App Library developer pages, Valhalla API documentation (costing options, `date_time`, HOV), OSM wiki tags (`maxspeed`, `enforcement`, `hov`), and the Ferrostar documentation. These were not re-fetched for this document; verify before relying on version-specific details.
