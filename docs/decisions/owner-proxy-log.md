# Decisions made by the project-owner stand-in

Each line is a decision the stand-in skill made for the owner. Reverse any of them by saying so.

- 2026-12-14 — Server bundle first region → Georgia (owner said so directly) — recorded for reference
- 2026-12-14 — App design: share road speeds on or off by default? → On, with a visible switch on the first-run location screen and in Settings — judgment call: traffic depends on it and spec rule 5 already makes speeds unlinkable; shown up front so it is a choice, not a buried default
- 2026-12-14 — App design: remember recent destinations? → Off by default; when on, kept on the phone only — rule 3 of "How to decide" (more private)
- 2026-12-14 — App design: Report from the map screen too, not only while navigating? → Yes, same sheet — judgment call: useful when parked, sends nothing new
- 2026-12-14 — App design: what happens when a "Still there?" or faster-route prompt gets no answer? → Close after 10 s; send nothing / keep current route — more private and the safe default while driving
- 2026-12-14 — App design: switch to a faster route automatically? → No, offer it with Keep / Switch — matches the spec's "offers a faster route"
- 2026-12-14 — App design: confirm reports before sending? → No dialog; hold the report on the phone for a 5 s Undo, then send — fewer distractions, and Undo never needs a second request
- 2026-12-14 — App design: how does first run show what each server covers without contacting every server? → The bundled community list file carries each server's name, area name and coverage outline — follows "choosing a server contacts no one but that server"
- 2026-12-14 — App design: how is a manually added second server used? → Only inside its own area, only after the user adds it; the app never picks one — follows "no automatic server switching" and "a user can add a second server manually"
- 2026-12-14 — App design: typeface? → Atkinson Hyperlegible Next, bundled (OFL) — judgment call: legibility at a glance; no font download
- 2026-12-14 — App design: Auto theme trigger? → Sunrise/sunset computed on the phone — no network, no light-sensor flicker
- 2026-12-14 — App UX design doc and mockup → Approved — serves the goals, follows the privacy rules and screen list
- 2026-12-14 — Feature survey: which features go in v1? → Speed limit/speedometer/overspeed alert, lane guidance, on-device saved places, avoid tolls/ferries/highways, multi-stop routes, better rerouting, dark mode/auto night, accessibility — all run on the phone or add no new data to the one route request; serve the "Waze-like turn-by-turn" goal (rule 3: more private, then more thorough)
- 2026-12-14 — Feature survey: which features wait for v1.x? → Hands-free reporting, speed cameras (off by default where illegal), offline maps, fuel/EV stations, parking, HUD, junction pictures, E2E ETA link — judgment call: each needs more build effort or a new hub piece; offline maps matches the owner's stated first post-v1 priority
- 2026-12-14 — Feature survey: which features are later? → Android Auto/CarPlay, departure-time planning, weather, school zones, HOV, offline voice commands, road-trip planning — judgment call: large or need new data sources; none is needed for the core promise
- 2026-12-14 — Feature survey: skip accounts, history, friends' live location, ads, analytics, cloud assistants, commercial feeds → Skipped, listed with reasons in the survey — spec anti-goals and privacy rules 1 and 2
- 2026-12-14 — Feature survey: E2E-encrypted ETA link and Android Auto → Proposed only; NOT approved to build — they add a hub endpoint (ETA link) and a Google-owned car host (Android Auto), which touch the spec's threat model and "no third party" anti-goal; sent to the real owner
- 2026-12-14 — Plan 3: which versions? → Ferrostar 0.61.0, maplibre-compose 0.13.0 (MapLibre Android 13.0.2), AGP 9.1.1, Kotlin 2.3.20, Gradle 9.3.1, compileSdk/targetSdk 37, minSdk 26 — matches Ferrostar's own build; verified by a throwaway build here, no Play Services or telemetry in the dependency tree
- 2026-12-14 — Plan 3: MapLibre's default Vulkan build or the OpenGL build? → OpenGL build — the Vulkan build marks Vulkan as required and hides the app from many older or cheaper phones (judgment call: reach)
- 2026-12-14 — Plan 3: which Android location source? → LocationManager GPS provider only, not the fused or network providers — on Google phones those are run by Google's location service (rule 3: more private); first fix may be slower
- 2026-12-14 — Plan 3: how do app and hub agree on road segments, and where do traffic colors come from? → segment tiles plus GET /v1/speeds?tile=, as the approved server bundle design fixes — recorded decision for Plan 2
- 2026-12-14 — Plan 3: how many decoy tiles? → at least 3, or half as many as the route's tiles, picked near the route, all requests shuffled, one tile per request — spec rule 3; judgment call on the number
- 2026-12-14 — Plan 3: send location with searches to rank nearby results? → No; searches send only the typed words — matches the What We Send screen (more private)
- 2026-12-14 — Plan 3: speed sharing outside navigation? → Only while navigating — a trip needs a clear start and end for the 500 m trimming (judgment call, more private)
- 2026-12-14 — Plan 3: how often to check for a faster route? → At most every 3 minutes, and only when a new closure, crash or slowdown appears on the remaining route — each check sends the current position to the router, so fewer checks are more private while still meeting "checks every few minutes"
- 2026-12-14 — Plan 3: official report source line → "From official sources." — the hub does not publish feed names; showing them needs a hub change (judgment call; the design's "From Georgia DOT" waits for that)
- 2026-12-14 — Plan 3: "Slow for N min" route chip → deferred to v1.x — needs a traffic-versus-route comparison the route response does not give directly (judgment call, simpler)
- 2026-12-14 — Plan 3: night map → the app recolors the server's day style on the phone — the server ships one style; no extra download (judgment call)
- 2026-12-14 — Plan 3: saved places storage → app-private file on the phone, never backed up (backup off), no extra encryption layer beyond Android's own; export/import later — owner said "stored only on the phone"; simpler
- 2026-12-14 — Plan 3: overspeed alert default → on screen and sound, 5 mph / 8 km/h over the posted limit for 3 s, no alert where OSM has no limit — survey item 1 (judgment call on margins)
- 2026-12-14 — Plan 3: release signing → key generated locally by a script that refuses to write inside the repo, never committed; unsigned builds when no key is present — keeps owner credentials out of the repo
- 2026-12-14 — Approve docs/superpowers/plans/2026-12-14-android-app.md (23 tasks) → approved; execution subagent-driven as already decided — follows the spec, the approved UX design and the server bundle contract; privacy rules unchanged
