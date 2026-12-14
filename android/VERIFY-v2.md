# v2 device checks

The checks from spec §12 that can't run in the build container: valhalla-mobile's native library, androidTest, and
real downloads, rendering and timing. Record each result with the device, Android version and date. Nothing here has
been run on a device yet.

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
`configHasNoTileUrl` reads the written config.

- `:app:compileDebugAndroidTestKotlin`: BUILD SUCCESSFUL in the container, 2026-12-14.
- `:app:connectedDebugAndroidTest`: **not run** (no device or emulator in the container), 2026-12-14.

| Device | routesOnFixture | probePassesOnFixture | configHasNoTileUrl | Date |
|---|---|---|---|---|
| | | | | |

Also on a device: a trip inside the pack makes no network request (`adb shell dumpsys netstats` or a proxy log), and
a trip leaving the pack with only a hub saved shows "This trip goes outside your maps…" and sends nothing.

## 3. Georgia: Atlanta to Savannah

Route time and peak memory (target under 4 s and under 300 MB). Atlanta to Chattanooga works (border buffer).

| Device | Atlanta–Savannah time | Peak memory | Atlanta–Chattanooga | Date |
|---|---|---|---|---|
| | | | | |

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

| Device | Result | Date |
|---|---|---|
| | | |

## 6. Search

Under 150 ms. "piedmont hospital", "123 peachtree st" and "hartsfield airport" find the right place. (P3.) On the
fixture pack, `LocalSearchDeviceTest` checks that the bundled SQLite loads, has FTS5, passes the install check and
finds "South Ave" (it logs the time; the real target needs the Georgia pack).

| Device | Times | Results | Date |
|---|---|---|---|
| | | | |

## 7. Download resume and reuse

A Georgia download over Wi-Fi resumes after airplane mode in the middle. An update reuses the unchanged files.

| Device | Resume | Reuse | Date |
|---|---|---|---|
| | | | |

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
