# Private Nav for Android

The phone app: maps, search, routes, turn-by-turn directions, reports and traffic, all from the one
server the user chooses. No Google Play Services, no analytics or crash reporting, no account.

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
  same client.
- The app never logs locations, routes or server responses containing them.

## Device checks still to do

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
