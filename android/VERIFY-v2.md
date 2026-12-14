# v2 device checks

The checks from spec §12 that can't run in the build container: valhalla-mobile's native library, androidTest, and
real downloads, rendering and timing. Record each result with the device, Android version and date. Nothing here has
been run on a device yet. The full list is at the end ("Every device check, in one list"), with the steps
only the real owner can take.

Run the device tests with `./gradlew :app:connectedDebugAndroidTest` (from `android/`) on an emulator or phone.

## 1. valhalla-mobile loads (16 KB pages included)

valhalla-mobile 0.6.6, `libvalhalla-wrapper.so`, stripped by AGP with NDK r30 (30.0.16248370).
`tools/check-apk.sh` checks the LOAD alignment of every 64-bit `.so` (16 KB) on every release APK
(`verifyReleaseApk`). In the container, 2026-12-14: all 64-bit libraries are 0x4000 aligned, including
`lib/arm64-v8a/libvalhalla-wrapper.so` and `lib/x86_64/libvalhalla-wrapper.so`. Not blocking.

| Device | Android | Page size | Loads and routes | Date |
|---|---|---|---|---|
| arm64 emulator | | 4 KB | | |
| x86_64 emulator | | 4 KB | | |
| 16 KB page device or emulator (Android 15+) | | 16 KB | | |
| Real mid-range phone | | | | |

**Engine version (settled 2026-12-14):** valhalla-mobile 0.6.6's `src/valhalla` submodule is commit a919bb6, Valhalla's
3.9.2 release tag (its README badge also says 3.9.2). Packs are built with pyvalhalla 3.9.3. 3.9.3 changes no tile-format
code (`baldr/` untouched; the `graphtilebuilder.cc` change is an atomic temp-file write; the rest is narrative locales,
the wheel build and a multithreaded `GraphFilter`). The app sets `engineValhallaVersion = 3.9.2`, so the installer
refuses a pack from another major.minor (`EngineVersions`, `EngineVersionTest`). Check 2 confirms on a device that
3.9.2 reads the 3.9.3 tiles.

## 2. Fixture-pack route matches server mode (androidTest)

`LocalRoutingDeviceTest`: installs (with the app's engine-version check on) `app/src/androidTest/assets/fixture-pack/fixture.pnpack` with `importTar`,
trusting `test-key.json`, and routes way 100 of `bundle/tests/fixtures/sample.osm` end to end through Ferrostar's
real adapter and the native engine. Expected: the distance is within 5 % of `expected-route.json` (pyvalhalla 3.9.3,
926 m). `probePassesOnFixture` runs the install check's probe route (spec §7.7) with the real engine.
`configHasNoTileUrl` reads the written config. `closureIsHonouredOnDevice` routes the same trip with a closure
mid-way and expects the native engine to avoid it (request parity with the server's `exclude_polygons`).

- `:app:compileDebugAndroidTestKotlin`: BUILD SUCCESSFUL in the container, 2026-12-14.
- `:app:connectedDebugAndroidTest`: **not run** (no device or emulator in the container), 2026-12-14.

| Device | routesOnFixture | probePassesOnFixture | configHasNoTileUrl | closureIsHonouredOnDevice | Date |
|---|---|---|---|---|---|
| | | | | | |

Also on a device: a trip inside the pack makes no network request (`adb shell dumpsys netstats` or a proxy log), and
a trip leaving the pack with only a hub saved shows "This trip goes outside your maps…" and sends nothing.

## 3. Georgia: Atlanta to Savannah

Route time and peak memory (target under 4 s and under 300 MB). Atlanta to Chattanooga works (border buffer).

Steps:

1. Install the Georgia pack (Settings › Maps › Get maps, or import a `.pnpack` made with `tools/make-pnpack.sh`).
2. Remove every server (Settings › Your servers) so routing can only be local.
3. Search "Savannah", open the route preview, and time from the tap to the cards appearing (screen recording, or
   `adb logcat` timestamps). Repeat three times; record the slowest.
4. Peak memory: `adb shell dumpsys meminfo org.privatenav.app` right after the route appears (TOTAL PSS).
5. Route Atlanta to Chattanooga, Tennessee: a route appears (the pack's 25 km buffer covers the border).

| Device | Atlanta–Savannah time | Peak memory | Atlanta–Chattanooga | Date |
|---|---|---|---|---|
| | | | | |

Pack database memory (P3 R5): each installed pack version keeps up to 3 open connections per database (search and
data), each with SQLite's default page cache of up to about 2 MB. With Georgia installed, run 20 searches and pan
over Atlanta with traffic on, then `adb shell dumpsys meminfo org.privatenav.app` and note the "SQL" section's
`MEMORY_USED` and `PAGECACHE_OVERFLOW` (and TOTAL PSS). With two packs installed (import a second `.pnpack`), repeat.

| Device | Packs | SQL memory used | TOTAL PSS | Date |
|---|---|---|---|---|
| | 1 | | | |
| | 2 | | | |

## 4. Traffic probe

The probe (spec §7.4, `app/traffic/TrafficProbe.kt`) runs once per pack version, before the first on-device route with
a hub saved; the mode is stored in settings (`trafficModes`, "id@version") and shown under Settings → Maps → the pack
→ "Live traffic in routes": "On" (live), "On (refreshes every 2 min)" (reopen) or "Not available on this phone"
(off). Unit tests cover the decision with a fake engine (`TrafficProbeTest`); whether valhalla-mobile reads the
traffic file live, after a reopen or never can only be seen on a device.

Steps on each device:

1. `./gradlew :app:connectedDebugAndroidTest --tests '*LocalRoutingDeviceTest.trafficProbeFindsAMode'`, then
   `adb logcat -d -s TrafficProbeDevice` shows "traffic mode on this device: live|reopen|off". The test also checks
   the probe segments are zeroed afterwards and that the engine still routes.
2. With the Georgia pack and a hub saved: start a trip, then open Settings → Maps → Georgia. The row shows the same
   mode as step 1.
3. ETA: on a road with hub speeds well below its usual speed (or with a test hub publishing 10 km/h on a segment of
   the route), plan the same trip before and after the speeds arrive. In live mode the ETA grows on the next route;
   in reopen mode within 2 minutes of the speeds changing; in off mode it never changes.
4. Shortcuts: route Atlanta to Savannah with slow hub speeds on an I-16 segment. Check the route avoids it or its ETA
   includes it (Valhalla shortcut edges carry no live speed; a route that still runs the shortcut at free-flow time
   is recorded as "shortcuts ignore live speeds").

- `:app:compileDebugAndroidTestKotlin` with `trafficProbeFindsAMode`: BUILD SUCCESSFUL in the container, 2026-12-14.
- `:app:connectedDebugAndroidTest`: **not run** (no device or emulator in the container), 2026-12-14.

| Device | Mode | ETA changes | Shortcuts | Date |
|---|---|---|---|---|
| | | | | |

## 5. Map offline

Renders in airplane mode with no network request; with the hub removed, `adb shell dumpsys netstats` shows no traffic
for the app after the download.

Steps:

1. Install the Georgia pack, then remove every server.
2. Note the app's uid (`adb shell dumpsys package org.privatenav.app | grep userId`) and its bytes in
   `adb shell dumpsys netstats detail`.
3. Turn on airplane mode, open the app, pan and zoom around Atlanta and Savannah for a minute, search, and start a
   short trip.
4. The map draws everywhere inside Georgia, the hatched edge reads "Outside your Georgia map", and the uid's bytes
   in `dumpsys netstats` have not changed. Also check with Wi-Fi on (no airplane mode): still no change.

| Device | Result | Date |
|---|---|---|
| | | |

## 6. Search

Under 150 ms. "piedmont hospital", "123 peachtree st" and "hartsfield airport" find the right place. (P3.) On the
fixture pack, `LocalSearchDeviceTest` checks that the bundled SQLite loads, has FTS5, passes the install check and
finds "South Ave" (it logs the time; the real target needs the Georgia pack).

Steps:

1. `./gradlew :app:connectedDebugAndroidTest --tests '*LocalSearchDeviceTest'` (fixture pack).
2. With the Georgia pack and no server: type each query; the first result is Piedmont Atlanta Hospital, 123 Peachtree
   St NE, and Hartsfield-Jackson Atlanta International Airport. Time from the last keystroke to results with a
   screen recording (frame count); record the slowest of five.
3. The note under the field reads "Searches stay on this phone." With a full server saved and a query with no local
   result, one row "Search {server} instead" appears and nothing is sent until it is tapped.

| Device | Times | Results | Date |
|---|---|---|---|
| | | | |

## 7. Download resume and reuse

A Georgia download over Wi-Fi resumes after airplane mode in the middle. An update reuses the unchanged files.

Steps:

1. Settings › Maps › Get maps: the disclosure sheet names the source before anything is fetched (check with a proxy
   or `dumpsys netstats`: no bytes before "See the maps").
2. Download Georgia over Wi-Fi. At about 40 %, turn on airplane mode: the card says the download stopped; the
   notification shows it paused or waiting.
3. Turn airplane mode off: it resumes from where it stopped (the progress doesn't go back to 0; the hosting side or
   a proxy shows `Range` requests).
4. On mobile data with "Wi-Fi only" on, "Download over Wi-Fi" waits; only "Download now, using mobile data" uses it.
5. After a newer Georgia release: "Check for updates", then Update. Only the changed files are fetched (compare the
   bytes received with the manifest's sizes); the old map stays usable until the new one passes its check.
6. Kill the app mid-download and again during "Checking the new map": on restart the download goes on, and a map
   that fails its check rolls back with "Update not installed. The new Georgia map didn't pass its checks. Still
   using the map from {date}." in Settings › Maps (also when the rollback happens at the next start). Killing it once during the check's probe route runs
   the check again at the next start; only a second interrupted probe leaves a first install without local
   routing.
7. **"Checking the new map" duration (P3 R3).** Time the Georgia install from the card showing "Checking the new map"
   to the map being ready (screen recording). The database check (`quick_check` over every page) can't be cancelled,
   so Cancel or losing Wi-Fi during it takes effect only when it ends: record that wait too.
8. **Full disk during install.** Fill the phone until less than the sheet's "Needs about … free" is left but the
   download itself fits (for example with `adb shell dd if=/dev/zero of=/sdcard/fill bs=1m count=…`, then delete
   part of it during the download). When the install runs out of space while it is put in place, the card says
   "Not enough space. The Georgia map needs about … free while it installs. Free up space and try again." (not
   "Download stopped. The connection dropped."), the old map
   (if any) still works, and after freeing space Get maps › Download fetches nothing again (proxy: no file requests).
9. **Pack update during a trip.** Start a Georgia trip with a hub saved, then (from the notification, or Settings ›
   Maps on a second screen) confirm an update to a newer Georgia version mid-trip. The trip goes on, the next
   reroute uses the new version, live traffic
   for the old version is dropped (its working copy deleted) and the new version is probed before its first route.
   No crash, and nothing is sent that the trip didn't already send.

| Device | Resume | Reuse | Check duration | Full disk | Update during trip | Date |
|---|---|---|---|---|---|---|
| | | | | | | |

## 8. APK growth per ABI

Unsigned release APKs from the container, before (fc7122f) and after valhalla-mobile (Task 14). Native libraries are
now stored uncompressed (`useLegacyPackaging = false`), so the APK grows by more than the library's compressed size,
but the installed app no longer keeps a second, extracted copy.

| APK | Before | After | Growth |
|---|---|---|---|
| arm64-v8a | 22,018,108 | 28,980,883 | +6.96 MB |
| x86_64 | 22,154,493 | 29,804,617 | +7.65 MB |
| armeabi-v7a | 18,122,350 | 23,898,855 | +5.78 MB |
| universal | 61,100,674 | 87,559,872 | +26.5 MB |

`libvalhalla-wrapper.so` is 7.6 MB stripped on arm64 (133 MB as shipped in the AAR, with debug info). Every per-ABI
APK is under the 60 MB limit `check-apk.sh` enforces.

P3 adds the bundled SQLite (`androidx.sqlite:sqlite-bundled` 2.7.1, `libsqliteJni.so` about 1.05 MB per ABI, with
FTS5). The "After" column of the table above is Task 14's; P2's fix rounds then changed the universal APK (x86 engine
dropped: 87.6 MB to 79.2 MB at 3add5f2, per p2-report). Before (3add5f2, from the P2 report) and after (f94550c), in MB
(10^6 bytes):

| APK | Before (3add5f2) | After (f94550c) | Growth |
|---|---|---|---|
| arm64-v8a | 29.0 | 30.1 | +1.1 |
| x86_64 | 29.8 | 30.9 | +1.1 |
| armeabi-v7a | 23.9 | 25.0 | +1.1 |
| universal | 79.2 | 83.5 | +4.3 (four ABIs, x86 included) |

Record the size on a device (Settings › Apps) here:

| Device | App size installed | Date |
|---|---|---|
| | | |

## 9. v2 screens on a device (P6)

Unit and Robolectric tests cover these screens' rules; a device is still needed for the real look, TalkBack and the
system pieces (notifications, WorkManager, volume keys).

1. **Fresh install, first run.** Welcome reads "Maps, search and directions run on this phone." Get your map lists
   Georgia from the list built into the app with no network request (proxy or `dumpsys netstats`). Choosing it shows
   the disclosure sheet; Back dismisses it and nothing is contacted. Download over Wi-Fi, allow location, then
   Reports and traffic: "Not now" opens the map with no Report button, no traffic colors and no "Share road speeds".
2. **No hub.** Map: the chip reads "Georgia map, on this phone" (TalkBack "Georgia map, on this phone. See what we
   send."), no Report button. Driving: no Report button, no outside-the-area pill, volume-down twice and the headset
   button only change the volume (no report, no tone). Long-pressing the launcher icon shows no "Report hazard".
   Settings shows "Reports and traffic: Add a hub" and no
   "Share road speeds" or "Hands-free report" rows. Find along the route still lists fuel, charging and parking.
3. **Add a hub** (Settings › Reports and traffic › a community hub). The chip adds the hub's name (TalkBack "…Hub:
   {hub}. See what we send."), Report and traffic come back, and the hands-free keys work as in v1.1. The launcher
   icon's long-press menu now has "Report hazard" (cold start and warm, as in v1.1). Pin it to the home screen, then
   remove the last hub: the menu entry goes and the pinned copy is greyed out ("Add a hub to report hazards."); add a
   hub again and the pinned copy works. After the v1.1 → 2.0.0 upgrade (step 5), a "Report hazard" pinned under v1.1
   (id `report_hazard`, from the old manifest) is greyed out by the launcher, and the new one (`report_hazard_v2`)
   appears in the menu with a hub. If the menu entry doesn't appear, check in a debug build (Android Studio's
   debugger, Evaluate `org.privatenav.app.ReportShortcut.INSTANCE.getFailures()`) whether the launcher refused the
   sync; the count is never logged.
4. **What We Send** in four states (no hub; hub; hub and full server; no map with only a hub) matches `docs/design/2026-12-14-app-ux-design.md`
   §13 word for word, and the download row names the current source (GitHub, a custom host, or the hub). With a
   hub, pan the map and check in the hub's log (or a proxy) that only `/v1/reports` and `/v1/speeds` for the squares
   on screen are asked, as the reports row says.
5. **Migration (v1.1 → 2.0.0).** Install the v1.1 APK, add a server, change some settings, then install 2.0.0 over
   it. Saved servers and settings are kept, nothing new is contacted at start (proxy), and the map shows once:
   "Maps can now run on this phone. Download the Georgia map so your searches and routes stay here." Not now hides
   it for good; Get the map opens Settings › Maps with the disclosure sheet.
6. **60-day notice.** With a Georgia map built more than 60 days ago (or the phone's date moved forward), the map shows
   "Your Georgia map is from {month}." once for that map version; Check for updates opens Maps and starts the check
   (sheet first if the source wasn't accepted).
7. **Check automatically.** Off by default (`adb shell dumpsys jobscheduler | grep -A3 org.privatenav.app` lists no
   periodic job). Turning it on for an undisclosed source shows the sheet first. Once on: one periodic job, every
   30 days, unmetered network, battery not low. Turning it off removes it. Force a run with
   `adb shell cmd jobscheduler run -f org.privatenav.app <job id>`: only the catalog is fetched, and a newer version
   gives the notification "Georgia map update available" on its own "Map updates" channel (not "Map downloads");
   tapping it opens Settings › Maps (and does nothing over the driving screen); nothing downloads. Turning the
   switch on does not check at once: the job's first run is 30 days later.
8. **TalkBack** on Get your map, the disclosure sheet, Maps (progress bar and its live status line), the download
   notification's Pause and Cancel, the map chip, both notices and the new Settings row. Targets: 48 dp, driving 64 dp.

| Device | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | Date |
|---|---|---|---|---|---|---|---|---|---|
| | | | | | | | | | |

## Every device check, in one list

Before a 2.0.0 release, on at least one real phone (and the emulators named in §1):

- [ ] §1 valhalla-mobile loads: arm64 and x86_64 emulators, a 16 KB page device, a real mid-range phone.
- [ ] §2 `LocalRoutingDeviceTest` (fixture route within 5 %, probe, config, closure) and a trip inside the pack with
  no request.
- [ ] P2: on a 32-bit x86 emulator (the universal APK leaves out the x86 engine), the map and search work and a route
  shows "Directions from your maps aren't working on this phone. The map and search still work."; nothing is sent.
- [ ] P2 deferred: with the device run, try trimming server-only keys from `assets/valhalla-base.json` (`httpd`,
  the service and `/data/valhalla/...` paths) in `android/tools/make-valhalla-base.sh`; keep only what the native engine
  still needs to start and route (§1 and §2 must still pass).
- [ ] §3 Atlanta–Savannah under 4 s and 300 MB; Atlanta–Chattanooga routes.
- [ ] §4 traffic probe mode per device, ETA change, shortcut edges.
- [ ] §5 map offline in airplane mode, no bytes in `dumpsys netstats`.
- [ ] §6 search under 150 ms, the three queries, `LocalSearchDeviceTest`.
- [ ] §7 download resume, Wi-Fi only, update reuses files, kill and roll back (also at the next start); the
  download's foreground notification and WorkManager's network constraint on a real network change (P1);
  "Checking the new map" duration (P3 R3); a full disk during install; a pack update confirmed during a trip.
- [ ] §3 pack database memory with one and two packs (P3 R5).
- [ ] **Mixed v1.1 and v2 fleet** (final review I2): on a v2 full bundle with pack segment lists loaded
  (`[packs]` in hub.toml), a v1.1 phone and a v2 phone drive the same Georgia roads with "Share road speeds" on. The
  v1.1 phone's traffic colors and route traffic keep working in every tile, including tiles where the hub lists
  pack-only segments (they come with `way_id` 0 and `index` 0, which v1.1 ignores); the v2 phone shows both phones'
  speeds. See also `bundle/VERIFY.md` (speeds from both apps count together).
- [ ] P1: "Import a map file" opens the system file picker (SAF), imports a `.pnpack`, and MapLibre draws the
  imported `pmtiles://file://` map.
- [ ] §8 installed app size recorded.
- [ ] P3: the R8-shrunk release APK's search works (the bundled SQLite driver's JNI survives shrinking; its AAR ships
  consumer rules, unchecked here).
- [ ] §9 first run, no hub, add a hub (and the "Report hazard" shortcut appearing and going), What We Send, migration from v1.1, 60-day notice, automatic checks, TalkBack.
- [ ] v1 and v1.1 checks still to do (`android/README.md`, "Device checks still to do"): first launch without Play
  Services, a real server route with voice and rerouting, voice ducking, TalkBack order while driving, sunlight and
  night legibility, font scaling, the R8 release build at runtime, hands-free keys and the launcher shortcut, the
  heads-up display, camera alerts, the Find sheet, and a network capture (PCAPdroid) showing only the chosen hosts
  plus, during a download or update check, the chosen download source.

## Release steps

Before tagging 2.0.0 (and any later release):

1. Refresh the first-run snapshot from the published catalog: `tools/update-catalog.sh <tag> --app-snapshot`, then
   commit `android/app/src/main/assets/packs-catalog.json`. Its sizes feed first run's "About 900 MB" and the sheet's
   free-space line; the download itself always reads the live signed catalog.
2. Run every device check above.

## For the real owner (the stand-in can't do these)

- **Privacy amendment (spec §8.1).** v2 contacts the map download source the user chose. The anti-goal "the only
  network peer is the user's chosen server(s)" needs the owner's yes to the §8.1 wording before a release. The v1
  design's Non-goals line says offline maps are done in v2; the anti-goal itself is unchanged until then.
- **The pack signing key.** Run `tools/pack-key.sh new <folder outside every repo>` on your own computer, keep the
  folder and passphrase offline, and paste the printed public key into `android/core/.../pack/PackKeys.kt` and the
  hub's `[packs] public_keys`. Until then release builds install packs only from user-trusted keys
  (`tools/README.md`).
- **Publishing.** Publishing a pack release makes the map data public under the ODbL (attribution and share-alike,
  spec §14.3) and uses GitHub release assets under GitHub's terms. Both are the owner's decision; CI only makes
  drafts (`tools/README.md`, owner's steps).
- **The first real CI run** of `.github/workflows/packs.yml` (a monthly Georgia build to a draft release) has not
  happened: it needs the repository on GitHub with Actions enabled, and its time and storage are the owner's to
  spend.
- **The release key** for the APK (`android/README.md`, "Release key") and the device checks above.
- **Two wording edits made by the stand-in** (P6 review C1 ruling; P6 re-review 2): spec §8.2's sentence on what the
  hub sees (the map squares on screen go too, for their reports and traffic, without decoys) and §8.3 rule 3's
  wording ("area, not route": route squares with decoys, viewport squares without). Both describe v1.1's behaviour
  and loosen no rule, but the privacy rules are the owner's: please confirm or reword them.
- **The pack public key in the bundles.** Replace the placeholder `bundle/hub-only/pack-public-key.json` with the
  real pack public key (the same key as `PackKeys.kt`). Both bundles' setup read it (`bundle/hub-only/setup.sh`, and
  `bundle/setup.sh` for the optional pack mirror and `[packs]`); with the placeholder, setup stops and names the
  signing key.
