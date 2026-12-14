# Private Nav for Android

The phone app: maps, search, routes, turn-by-turn directions, reports and traffic. Since 2.0.0 it is
offline-first: a downloaded map pack (one US state) draws the map, searches and routes on the phone, and a hub
(any saved server) is optional, for hazard reports and live traffic only. A full v1 server still works for phones
without a pack and trips outside the packs. No Google Play Services, no analytics or crash reporting, no account.

Version 2.0.0 (`core/src/main/kotlin/org/privatenav/core/Version.kt`). Upgrading from 0.1.0 (v1.1) keeps saved
servers and settings and contacts nothing new; a card on the map offers the map download once.

## Prerequisites

- JDK 21
- Android SDK with platform 37.2 (`platforms;android-37.2`) and build-tools 37.0.0; set `ANDROID_HOME` or write `sdk.dir=...` in
  `android/local.properties` (gitignored)
- Optional: a Maven Central mirror, if your network can't reach `repo.maven.apache.org`. Put it in
  `~/.gradle/gradle.properties`:

  ```properties
  privatenav.mavenCentralMirror=https://maven-central.storage-download.googleapis.com/maven2/
  ```

## Build and test

```bash
cd android
./gradlew test                 # unit and Robolectric UI tests (core + app)
./gradlew lint                 # Android lint
./gradlew check                # tests, lint and the tracker guard below
./gradlew assembleDebug        # debug APKs in app/build/outputs/apk/debug/
./gradlew assembleRelease      # release APKs in app/build/outputs/apk/release/
```

Release builds are shrunk with R8 (`app/proguard-rules.pro`) and split per ABI: `arm64-v8a`,
`armeabi-v7a`, `x86_64` and a universal APK. Version codes are `major*10000 + minor*100 + patch` (from
`core/src/main/kotlin/org/privatenav/core/Version.kt`) times 10, plus 0 (universal), 1 (armeabi-v7a),
2 (arm64-v8a) or 3 (x86_64).

## Map packs

- Format and keys: `packs/README.md` and spec `docs/superpowers/specs/2026-12-14-v2-offline-first-design.md`
  §7.2. The app reads packs in `core/.../pack/` and installs them with `app/.../packs/PackManager.kt`
  (WorkManager download, one pack at a time, Wi-Fi only by default, resumable, signature and hash checks, an
  install check that rolls a bad update back).
- Nothing contacts a download source before its disclosure sheet is accepted. Downloads use their own OkHttp
  client that resolves only the source's hosts (`packHttpClient`); the source is GitHub by default, a custom
  https mirror, or a hub's mirror. "Import a map file" (`.pnpack`, made with `tools/make-pnpack.sh`) needs no
  network at all.
- "Check automatically" is off by default. When on, `UpdateCheckWorker` runs every 30 days on unmetered Wi-Fi with
  the battery not low, reads only the signed catalog, and offers an update in a notification; it never downloads.
- First run lists the packs from a snapshot built into the app (`app/src/main/assets/packs-catalog.json`), so
  choosing one contacts no one; the download reads the source's live catalog first. **Release step:** refresh the
  snapshot with `tools/update-catalog.sh <tag> --app-snapshot` before every release (`VERIFY-v2.md`, "Release
  steps"); its sizes are estimates until then.
- Release builds trust only the key in `PackKeys.kt`. Until the owner's real key is pasted there (see
  `tools/README.md`), a release build installs packs only from keys the user adds under Settings › Maps ›
  Advanced › Trusted map keys.

### Fixture pack

`app/src/androidTest/assets/fixture-pack/` holds a tiny signed pack built from `bundle/tests/fixtures/sample.osm`
by the real pipeline (`tools/make-fixture-pack.sh`, which needs `bundle/tests/.venv` and osmium-tool): the
`.pnpack`, the public key that signed it (the private key is never written) and the server-mode route for the
same trip. Unit tests build their own packs in memory (`core/src/testFixtures/.../FixturePacks.kt`).

### Device tests

```bash
./gradlew :app:connectedDebugAndroidTest   # needs an emulator or phone
```

`LocalRoutingDeviceTest` (the native engine routes the fixture pack, the install probe, the traffic probe) and
`LocalSearchDeviceTest` (bundled SQLite with FTS5). They and every other device-only check are listed with steps in
`VERIFY-v2.md`; none has been run yet.

## Release key

The release key signs every update. Android refuses an update signed with a different key, so **if the key
is lost, every user has to uninstall and reinstall** (losing saved places and settings) to get updates.

1. Generate it once, outside this repository:

   ```bash
   tools/make-release-key.sh ~/private-nav-keys
   ```

   The script refuses to write inside a git work tree, asks for the passwords (they never appear on the
   command line) and prints the lines for `keystore.properties`.
2. Store the `.jks` file and both passwords in a password manager, and keep an offline backup
   (for example an encrypted USB stick).
3. Point the build at it with `android/keystore.properties` (gitignored):

   ```properties
   storeFile=/home/you/private-nav-keys/privatenav-release.jks
   storePassword=...
   keyAlias=privatenav
   keyPassword=...
   ```

   or with environment variables `PN_KEYSTORE`, `PN_KEYSTORE_PASSWORD`, `PN_KEY_ALIAS`, `PN_KEY_PASSWORD`.
   With neither, `assembleRelease` still works and produces unsigned APKs, with one warning line.

Never commit the key, the passwords or `keystore.properties`; `.gitignore` covers `*.jks`, `*.keystore` and
`android/keystore.properties`. Check a signed APK with:

```bash
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

F-Droid builds apps from source and signs them with its own key, unless reproducible builds are set up
later; APKs signed with this key and F-Droid's are not interchangeable updates of each other.

## Privacy guards

- `./gradlew verifyNoTrackers` (part of `check`) fails if any Play Services, Firebase, crash-reporting,
  analytics or ad module is on a runtime classpath, including Ferrostar's `google-play-services` module.
- `tools/check-apk.sh <apk>` fails if the APK asks for any permission outside the allowlist
  (internet, location, network state, foreground location service, notifications, wake lock) or requires
  Vulkan.
- At runtime every request goes through one OkHttp client whose DNS step refuses any host that is not one of
  the user's chosen servers (`core/.../net/HostAllowlist.kt`); MapLibre's tile and style loading uses the
  same client. Pack downloads and update checks use a separate client limited to the chosen download source's
  hosts, and only after its disclosure sheet.
- With a pack and no hub the app makes no request after the download, except the update checks the user starts
  or turned on (no Report button, traffic, speed sharing or hands-free report without a hub).
- The app never logs locations, routes or server responses containing them.

## Device checks still to do

The v2 checks, and this list, are collected with steps in `VERIFY-v2.md` ("Every device check, in one list").

These can't run in CI or on this build machine (no emulator acceleration), so they need a real phone or an
emulator before a release:

- First launch on a phone without Play Services (a de-Googled phone, or an emulator image without Google
  APIs): onboarding, location permission, map shows.
- A real route and full navigation on the Georgia server: Valhalla route, voice prompts, rerouting, arrival.
- Voice ducking: music lowers during prompts and comes back after.
- TalkBack order on the driving screen: turn sign, then prompt, then trip bar, then Report.
- Legibility in direct sunlight and at night (Auto map colors switching at sunset).
- Font scaling: planning screens at 200 %, driving screen capped at 130 %.
- The R8 release build at runtime: Ferrostar's JNA/uniffi bridge and MapLibre's native callbacks must
  survive shrinking (keep rules in `app/proguard-rules.pro`).
- v1.1: an isolated volume-down double press and the headset button reaching the app while driving (every
  press still changing the volume, a single press canceling within 5 s), the "Report hazard" launcher shortcut, the heads-up display reflected in a windshield
  at night and its full brightness, camera alerts against a server built with `camera_alerts = true`, and the
  Find sheet adding a stop on a real route.
- A network capture showing traffic only to the chosen server's hosts, for example with PCAPdroid in
  no-root mode (also on F-Droid).
