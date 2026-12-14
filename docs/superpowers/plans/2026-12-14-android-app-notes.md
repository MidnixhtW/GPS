# Plan 3 (Android app): execution notes

Plan: `docs/superpowers/plans/2026-12-14-android-app.md` (23 tasks). Branch `feat/android-app`, base `6442868`,
code head `2eb9dec`. Not merged into main; the coordinator merges after independent review.

## Status

All 23 tasks are done, each with TDD and a self-review against its brief and the global constraints.

- Tests: 281 passing, 0 failing (core 166 in 36 classes, app 115 in 22 classes, Robolectric for UI).
- `./gradlew clean test lint assembleRelease check`: BUILD SUCCESSFUL. Lint has 0 errors; the 17 warnings are
  unused strings kept for upcoming copy, plus 2 `LogNotTimber` warnings on clip-id-only logs.
- `apksigner verify`: all four APKs verify (v2), signer `CN=Private Nav`.
- `tools/check-apk.sh`: OK. Only allowlisted permissions, and no Vulkan requirement.
- `verifyNoTrackers`: OK. The `releaseRuntimeClasspath` has no Play Services, Firebase, crash-reporting,
  analytics, ad or Mapbox groups. Third-party groups are androidx, JetBrains/Kotlin, Ferrostar, JNA, MapLibre
  (gl, compose, spatialk), OkHttp/Okio, Gson, Guava, Timber, Touchlab.
- R8 output still contains `uniffi.ferrostar`, `com.sun.jna.Native`, MapLibre `NativeMapView` and
  `HttpRequestImpl`, along with `libferrostar.so`, `libjnidispatch.so` and `libmaplibre.so`.
- Unsigned path: with `keystore.properties` moved away, `assembleRelease` prints one warning line and writes
  `*-release-unsigned.apk`.
- `git status` shows no `.jks`, `.keystore` or `keystore.properties` file.

### Release APKs (copied to `/home/user/private-nav-release/`, built from `2eb9dec`)

| File | Bytes | SHA-256 |
|---|---|---|
| app-universal-release.apk | 64938967 | fe6857dc668229791ff340ffc4a08cc45a7d00a3fba64892bd7f7da5360bb031 |
| app-arm64-v8a-release.apk | 19687377 | 3d700784a8035a8c052b53e7e3d3dcdea87fbc65dadfa988a353d0db71cc2358 |
| app-armeabi-v7a-release.apk | 15101275 | cd511381f80c61a32f3cbd44dd7ecfc2651cbdb9cfb8691fe5e25b82fda2d681 |
| app-x86_64-release.apk | 19717714 | 235eef52b8219522941089c5b41abbc6ff40a02dac34fb1536233314151a857c |

Version 0.1.0. Version codes: 1000 (universal), 1001 (armeabi-v7a), 1002 (arm64-v8a), 1003 (x86_64).

**These APKs are signed with a throwaway build key**, generated with `tools/make-release-key.sh` at
`/home/user/private-nav-release-key/`, which is outside the repository. It is not the owner's release key. Do not
publish them. The owner should generate the real key and keep it safe as described in `android/README.md`. Nothing
was published or uploaded.

## Audit rounds

Round 1 (branch `fix/android-review`): three independent reports (privacy, build, owner audit). All Critical and
Important findings were fixed with tests, except owner-audit I9 (real voice clips), which stayed with the real owner.
I9 is now done: the owner approved recording the clips with ElevenLabs, and they ship in
`app/src/main/assets/voice/en-us/` (branch `feat/voice-clips`).
The verdicts are marked on each ruling below. Details: the fix report for round 1.

There were no independent audit rounds. This session had no subagent tool, so each task was reviewed only by me,
against its brief. As instructed, that self-review is not the final review: the coordinator runs fresh reviews and
the owner-skill audit.

## Rulings (with cost if wrong)

1. **[Accepted (independent review required before merge; done)]** Execution was inline (executing-plans) with self-review, because there was no subagent tool. Cost: less
   independent review until the coordinator's audit.
2. **[Accepted]** `PlacesStore` loads in `init` and also exposes `load()`, because the plan's text and test disagreed. Cost:
   trivial.
3. **[Accepted; needs a device check]** Ferrostar 0.61 API names come from the real jars, not the plan's spike. Examples: `CorrectiveAction.DoNothing`,
   route duration taken as the sum of step durations, and the roundabout exit read from the next step. Cost: needs a
   device check.
4. **[Accepted]** Tile12 for NYC uses the hub's real value (1205, 1540), not the plan's 1087. Cost: none, since it matches the hub.
5. **[Accepted]** Task 4 was done before Task 3 because of a dependency. Cost: none.
6. **[Accepted; DnsGuardTest now covers it]** The host allowlist is enforced in DNS as well as in the interceptors, so an unlisted host is refused before any
   connect. Cost: none (stricter).
7. **[Accepted]** `ReportRepository` stops a refresh on RATE_LIMITED as well as on UNREACHABLE, and tile results are shown for up
   to 15 min. Cost: small UX tuning.
8. **[Accepted; needs a device check]** `FerrostarForegroundService` is declared in our manifest, and `DriveState` is extended with
   position, course, accuracy and time. Cost: needs a device check.
9. **[Accepted]** Distance clips snap within ±15 % (the plan said ±25 %, which fails the plan's own test). Cost: fewer distance
   words in some prompts.
10. **[Accepted (audit minor 19)]** "Arrived" is spoken only under 60 m. A turn with no modifier says nothing rather than a wrong maneuver. Cost: an
    occasional silent prompt.
11. **[Accepted]** `ServerRepository` takes a `ServerChecker` interface instead of `Discovery` directly. Cost: trivial.
12. **[Accepted]** `GpsLocationProvider.lastFix`, held in memory only, feeds coverage and hub selection. Cost: none.
13. **[Accepted]** The night style also recolors water lines and every symbol halo. Cost: none.
14. **[Accepted]** MapLibre's HTTP client is installed by `AppGraph.installMapHttp()` before the first map is shown, because its
    static init loads native code. Cost: if a map were ever shown before install, it would use MapLibre's default
    client.
15. **[Accepted, with the decided What We Send copy]** A logs-on server can still be chosen, with a warning, as the design copy describes. "Use another server" makes
    the found server the selection. Cost: none.
16. **[Extended: router, reroutes, map style, search and coverage also use the server you're inside, else the primary; speed items go to the server that covered the segment]** Hub calls go to `registry.serverFor(lastFix)`: the primary when the position is unknown, and no server when
    outside every area. Cost: none.
17. **[Accepted]** Search errors show "Couldn't search. <name> didn't answer.", which is not in the design copy. Cost: a copy
    tweak.
18. **[Changed: only 400/404 mean no route; 429 and 5xx say the server didn't answer]** "Add stop" inserts before the final destination. Some route-card chip wording is not in the design (Police
    reported, Road closed, and so on). A 4xx from the router means "no route". Cost: copy tweaks.
19. **[Rejected and implemented: speed tiles are fetched with the report tile plan, traffic is drawn in preview and navigation, slow metres feed RecheckPolicy]** `DriveSource` sits between the navigation view model and Ferrostar so the trip logic is testable. Prompts are
    voiced when first shown. Recheck has no per-route traffic data, so `slowOnRouteM` is 0. Cost: fewer
    traffic-driven reroute offers.
20. **[Extended: Still there?, Faster route and Left area use the same bottom spot]** Each view model owns a `ReportController` that wraps `ReportFlow`. The report goes to the server covering the
    spot, and fails with no server. The sent, canceled and failed cards use the bottom prompt spot (design §8
    fix 4). The sheet scrolls. Cost: moving a slot.
21. **[Changed: per-screen ViewModelStores; AppFlowTest covers two trips, Resume, repeat destination and add-stop back-out]** The "survives recreate" test rebuilds the composition around the same view model instead of calling
    `ActivityScenario.recreate`. Cost: a weaker test of the real configuration-change path.
22. **[Accepted]** Settings shows Remove and Make primary only when there are two or more servers. Adding never changes the primary
    unless it is the first server. Cost: the user can't empty the list from Settings.
23. **[Accepted]** The source URL is copied with a long press, and no browser intent is used. Cost: none.
24. **[Cap and flow accepted; haptic gating changed (always fires on a maneuver cue); reduced motion accepted]** The font cap (1.3) lives inside `NavContent`. The haptic cue goes through a view-model SharedFlow, so no View
    is held by the view model. Reduced motion is read once per activity composition. Cost: toggling reduced motion
    needs an activity recreate.
25. **[Accepted]** R8 keeps all of `org.maplibre.android.**`, `com.sun.jna.**` and `uniffi.ferrostar.**`. Cost: a larger APK, in
    exchange for avoiding JNI crashes that can't be tested here.
26. **[Accepted; versionCode now refuses minor/patch >= 100]** The version name and code come from `CoreVersion.NAME`, parsed by Gradle. The key script also refuses to
    overwrite an existing key. Cost: none.

## Deferred minors

- ~~Report badges on the map: 30 dp tap area, day colors at night.~~ **Deferral rejected by the owner audit; fixed:**
  48 dp badge drawables (30 dp visible), night tints.
- ~~What We Send "no logs"/"one place" wording.~~ **Decided by the owner audit; fixed** with the logged copy
  (multi-server intro, per-server logs sentence, stops, segment tiles, 15-minute hold).
- ~~Map-badge TalkBack label.~~ **Folded into audit I5; fixed:** the map exposes the shown reports as accessibility
  custom actions ("Crash report. Open details.").
- About 15 strings are unused for now (lint `UnusedResources`).
- Reduced motion isn't re-read if the user changes it while the app is open.

## Speed-item hold time

Speed items may be held on the phone for up to 15 minutes before they are sent: only later, never sooner than
30 s. The spec says "30 s to 5 min"; the longer hold lets the queue apply the last-500 m trim before anything goes
out. Sending later never makes an item easier to link, so this stays within privacy rule 5 (owner audit round 2;
What We Send already says "30 seconds to 15 minutes later").

## Deferred past v1 (owner audit round 2)

| Item | What | Target |
|---|---|---|
| Audit minor 2 | Voice button placement (fine now that prompts replace the trip bar) | v1.1 |
| Audit minor 7 | Middle dots in meta strings | v1.1 |
| Audit minor 8 | Text label on the coverage edge (preview banner and driving pill already say it in words) | v1.1 |
| Audit minor 9 | Official-report ring (the details sheet says the source) | v1.1 |
| Audit minor 10 | Welcome hero | v1.1 |
| Audit minor 11 | Title 22 sp, 64 dp rows, 60 dp search pill (cosmetic; targets already ≥ 48 dp) | v1.1 |
| Audit minor 12 | Hard-coded English strings | v1.1, with localization |
| Audit minor 17 | Servers outside-area state (What We Send explains the per-area rule) | v1.1 |
| Audit minor 19, I2 note | "Arrived" under 60 m; haptic needs a clip phrase (no bare far clip, so no vibration) | Device log |
| Build minors 7, 9, 10, 15 | Device checks | Device test pass |
| Build minor 12 | Overspeed tone repeats after a GPS dropout | v1.1, unless the device test shows it is frequent |
| Build minor 16 | Settings decode resets to defaults | Before the first update ships (v1 has no earlier version to migrate from) |
| Build minor 17 | CI actions pinned by SHA, Gradle wrapper validation | Before publishing |
| Privacy M7 | Start/end trim at intermediate stops (items are unlinkable; spec is silent) | v1.1, with the relay work |
| Privacy M2, M5, M6, M11, M12 | Accepted as described in the round-1 fix report | Closed |

Done for the v1 release candidate on `fix/android-v1-minors`: R1 (stale "Trip ended"), R2 (lane fill and
contrast), R3 ("Searching…" live region), R4 (options sheet scrim and back), R5 (approximate location), R6 (alerts
never cut off a turn instruction), and the re-review's TLS comment fix. Audit minor 15 (Resume opens route preview
with fresh routes) is now written into design section 6.

## Items for the real owner

- Generate and back up the real release key (`android/tools/make-release-key.sh`). Losing it forces users to
  reinstall.
- Publishing (GitHub release, F-Droid, any store) was not done and needs the owner's decision. F-Droid signs with its
  own key unless reproducible builds are set up.
- ~~Choose What We Send copy for a logs-on primary server and for multiple servers.~~ Decided in the owner audit.
- ~~Real voice clips (audit I9): generating them costs ElevenLabs credits and needs license acceptance.~~ Done
  2026-12-14: the owner approved spending the credits; recorded with the library voice Odette under the owner's
  paid ElevenLabs plan. See `android/voice/README.md`.

## Real-device checks still needed (no emulator acceleration here)

- First launch on a phone without Play Services: onboarding, permission, map.
- A real Valhalla route and full navigation on the Georgia server: voice, rerouting, arrival, foreground service.
- The R8 release build at runtime (Ferrostar JNA/uniffi, MapLibre JNI, kotlinx.serialization).
- Voice ducking over music, and the haptic cue on maneuvers.
- TalkBack order on the driving screen: turn sign, prompt, trip bar, Report.
- Two trips in one session, and Resume (after the per-screen ViewModelStore fix).
- Legibility in sunlight and at night, and the Auto theme switching at sunset.
- Font scaling on a real device: 200 % on planning screens, the 1.3 cap while driving.
- A network capture (for example PCAPdroid) showing traffic only to the chosen server's hosts.
- Approximate-only location on Android 12+: the precise-location banner and Open settings (app settings page).
- An overspeed or report tone during a turn instruction: the tone plays after the instruction, not over it.
- The 48 dp map badge hit box, and system back closing the route options sheet.
