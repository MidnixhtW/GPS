# Android App Implementation Plan (Plan 3)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the Private Nav Android app: turn-by-turn driving navigation on Ferrostar + MapLibre against one user-chosen Private Nav server, with hazard reports, "Still there?" votes, unlinkable speed sharing, traffic colors, bundled voice clips, and a signed release APK, contacting nothing but that server.

**Architecture:** A Gradle project at `android/` with two modules. `:core` is plain Kotlin/JVM (no Android): geometry, server discovery, the network allowlist, the hub client, tile/decoy planning, the speed-sharing pipeline, Valhalla request options, trip logic (coverage, prompts, faster route, overspeed), voice phrase assembly, sun times, night style, settings models and the saved-places store. Everything privacy-critical lives there and is covered by fast JUnit tests. `:app` is the Android app: Compose UI, Ferrostar (routing, navigation state, foreground service), MapLibre map layers, audio, DataStore, and Robolectric/Compose UI tests. Screens take the map as a composable slot so UI tests run without native MapLibre.

**Tech Stack:** Kotlin 2.3.20, AGP 9.1.1 (built-in Kotlin), Gradle 9.3.1, Jetpack Compose (BOM 2026.02.01) + Material 3, Ferrostar 0.61.0, maplibre-compose 0.13.0 on MapLibre Android 13.0.2 (OpenGL build), OkHttp 5.3.2, kotlinx-serialization 1.11.0, coroutines 1.11.0, DataStore, JUnit 4, Robolectric 4.18.1, MockWebServer 5.3.2.

**Spec:** `docs/superpowers/specs/2026-12-14-private-nav-design.md` (binding). **Design:** `docs/design/2026-12-14-app-ux-design.md` + `docs/design/app-mockup/index.html` and `screens/*.png` (approved; copy, tokens, targets and flows are binding). **Server contract:** "Contract for Plan 3" and "Service URLs" in `docs/superpowers/specs/2026-12-14-server-bundle-design.md` (on branch `feat/server-bundle`; read it with `git show origin/feat/server-bundle:docs/superpowers/specs/2026-12-14-server-bundle-design.md` until merged). Hub API: `hub/README.md`, `hub/src/api/*.rs`. Feature picks: `docs/research/2026-12-14-gps-feature-survey.md` + `docs/decisions/owner-proxy-log.md`.

**In this plan (v1):** everything in the spec's Android section and the UX design, plus the owner's v1 feature picks: speed limit display + speedometer + overspeed alert; lane guidance; saved places on the phone only; avoid tolls / ferries / highways; multi-stop routes; better rerouting; dark mode; accessibility.

**Later (not in this plan):** v1.x: hands-free reporting, encrypted ETA link, speed/red-light cameras, offline maps, fuel/EV stations, parking, heads-up display, junction pictures, saved-places export/import, "Slow for N min" route chip. Later: Android Auto. Real voice clips come from the voice plan (this plan ships placeholder clips behind the final interface).

## Global Constraints

- No Google Play Services, Firebase, Play Core, crash reporting, analytics, ads or telemetry SDK in any configuration. `:app:verifyNoTrackers` (Task 1) fails the build otherwise. Never depend on `com.stadiamaps.ferrostar:google-play-services`.
- Location only through `android.location.LocationManager`, `GPS_PROVIDER` only (no `FUSED_PROVIDER`/`NETWORK_PROVIDER`: on Google phones those are backed by Google's location service).
- The app opens network connections only to hosts of the user's chosen server(s): the server address and the hosts in its `services` URLs. Enforced by an OkHttp network interceptor on the single shared client, which Ferrostar routing and MapLibre tiles also use. No other host, ever: no font, style, sprite, list or update download.
- No identity: no device/install/advertising IDs, no cookies (`CookieJar.NO_COOKIES`), no HTTP cache, fixed `User-Agent: PrivateNav`, no session tokens.
- Reports: body is exactly `{"type","lat","lon"}` with lat/lon rounded to 4 decimals (~10 m) on the phone; sent only after the 5 s Undo window.
- Report fetch by zoom-12 tile only, one tile per request, route tiles plus decoys, shuffled. Never by route shape.
- Speed items: exactly one `{"way_id","index","speed_kmh"}` per request, sent 30 s to 5 min (uniform) after passing the segment, never from the first or last 500 m of a trip, only while navigating, inside coverage, with "Share road speeds" on.
- Searches send only the typed words (`q`, `limit`, `lang`): no location bias.
- Route requests: Valhalla `/route` at `<services.routing>/route`, `costing: auto`, `"date_time": {"type": 0}`, closures as `exclude_polygons`.
- Community server list: one file in this repo (`servers/community.json`), copied into the APK at build time, never downloaded.
- No backups of app data off the phone: `android:allowBackup="false"` and data-extraction rules excluding everything.
- F-Droid-compatible: only free-software dependencies from Google Maven and Maven Central; `dependenciesInfo { includeInApk = false; includeInBundle = false }`; app license GPL-3.0-or-later.
- English only. All user-facing strings exactly as the design doc's section 7 copy, in `app/src/main/res/values/strings.xml`.
- Targets: 48 dp minimum; 64 dp while driving; Report 88 dp while driving, 72 dp on the map; Yes/Gone and Keep/Switch half-width × 72 dp.
- Versions (verified by a throwaway build in this container on 2026-12-14): JDK 21 host, Java/Kotlin bytecode 17, Gradle 9.3.1, AGP 9.1.1, Kotlin 2.3.20, compileSdk 37 (`platforms;android-37.0`), targetSdk 37, minSdk 26, build-tools 37.0.0, Ferrostar 0.61.0, maplibre-compose 0.13.0, MapLibre Android 13.0.2 (`org.maplibre.gl:android-sdk-opengl`), Compose BOM 2026.02.01, activity-compose 1.13.0, lifecycle 2.10.0, OkHttp 5.3.2, kotlinx-serialization-json 1.11.0, kotlinx-coroutines 1.11.0, desugar_jdk_libs 2.1.5, Robolectric 4.18.1 (tests run on SDK 36), mockwebserver3 5.3.2, JUnit 4.13.2. Not exercised by the spike (pick these, bump only if they fail): datastore-preferences 1.3.0, turbine 1.2.1.
- Environment: `ANDROID_HOME=/opt/android-sdk` (installed, licenses accepted). Maven Central rate-limits this container (HTTP 429); `~/.gradle/gradle.properties` sets `privatenav.mavenCentralMirror=https://maven-central.storage-download.googleapis.com/maven2/`, which the build uses instead of `mavenCentral()` when present. No KVM here, so no emulator: no instrumented tests in this plan. Device checks are listed in `android/README.md` (Task 23).

## Review Focus

1. **GPS dropouts and jumps** (tunnels, urban canyons, a 300 m accuracy fix): navigation keeps running, and the speed sampler must not emit a segment speed from bad fixes. Pinned in Task 7 (`ignoresInaccurateFixesAndGaps`).
2. **Server unreachable mid-trip or phone offline**: directions continue, pill shows, a report that fails to send says so and is not retried, speed items are dropped, not queued for later. Pinned in Task 6 (`failedSendReportsFailureOnce`) and Task 7 (`sendFailureDropsItem`).
3. **Rotation / activity recreation during the 5 s Undo or a prompt**: the pending report is neither sent twice nor lost silently; prompts survive. Pinned in Task 20 (`pendingReportSurvivesRecreate`).
4. **A server that changes or misbehaves**: malformed or partial `/.well-known/private-nav`, service URLs on new hosts after a re-check, redirects to another host. Allowlist follows the current info; redirects to unknown hosts are blocked. Pinned in Task 3 (`rejectsInfoWithoutServices`) and Task 4 (`blocksRedirectToOtherHost`).
5. **Location permission denied or revoked, or GPS off**: map works without the blue dot, Go and Report explain instead of failing. Pinned in Task 16 (`noLocationShowsLocationOffBanner`).

---

## File Structure

```
android/
  settings.gradle.kts            repos (mirror property), modules :core :app
  build.gradle.kts               plugin aliases (apply false)
  gradle.properties              jvmargs, android.useAndroidX
  gradle/libs.versions.toml      every version in Global Constraints
  gradle/wrapper/*, gradlew      Gradle 9.3.1
  README.md                      build, test, release key handling, device checks
  tools/check-apk.sh             aapt2 permission/feature allowlist check
  tools/make-release-key.sh      generates the release keystore outside the repo
  tools/make_placeholder_clips.py writes placeholder WAVs for every clip id
  voice/clip-ids.txt             canonical clip id list (one per line)
  core/
    build.gradle.kts
    src/main/kotlin/org/privatenav/core/
      geo/        LatLng.kt Geo.kt Polyline.kt Polyline6.kt Tile12.kt Coverage.kt
      server/     ServerInfo.kt Discovery.kt CommunityList.kt ServerRegistry.kt ServerHealth.kt
      net/        HostAllowlist.kt HttpClients.kt
      hub/        HubModels.kt HubClient.kt
      reports/    TilePlanner.kt ReportRepository.kt ReportFlow.kt Ages.kt
      speeds/     SegmentTiles.kt SegmentMatcher.kt SpeedSampler.kt SpeedUploadQueue.kt Traffic.kt
      routing/    RouteOptions.kt ValhallaOptions.kt Closures.kt
      nav/        CoverageTracker.kt StillThere.kt PromptArbiter.kt FasterRoute.kt RecheckPolicy.kt Overspeed.kt Odometer.kt
      voice/      ClipIds.kt PhraseAssembler.kt
      search/     PhotonClient.kt
      places/     Place.kt PlacesStore.kt
      settings/   Settings.kt
      theme/      SunTimes.kt NightStyle.kt
    src/test/kotlin/org/privatenav/core/...   mirrors main
    src/test/resources/                        fixtures (info.json, photon.json, segment tile, style.json)
  app/
    build.gradle.kts
    proguard-rules.pro
    src/main/AndroidManifest.xml
    src/main/res/xml/data_extraction_rules.xml, backup_rules.xml, network_security_config.xml
    src/main/res/values/strings.xml, font/ (Atkinson Hyperlegible Next + OFL.txt), drawable/ (badges, glyphs)
    src/main/assets/voice/placeholder/*.wav    generated by tools/make_placeholder_clips.py
    src/main/kotlin/org/privatenav/app/
      PrivateNavApp.kt AppGraph.kt MainActivity.kt AppRouter.kt
      data/       SettingsStore.kt ServerRepository.kt
      location/   GpsLocationProvider.kt LocationPermission.kt
      routing/    PrivateNavRouteProvider.kt NavigationEngine.kt FerrostarMapping.kt
      voice/      ClipPlayer.kt AssetClipPlayer.kt ClipInstructionObserver.kt
      map/        MapStyleLoader.kt PrivateNavMap.kt ReportLayer.kt TrafficLayer.kt CoverageLayer.kt
      ui/theme/   Color.kt Type.kt Theme.kt
      ui/components/ ServerChip.kt ReportButton.kt ReportBadge.kt Banner.kt PromptCard.kt RouteCard.kt
      ui/onboarding/ WelcomeScreen.kt ChooseServerScreen.kt AllowLocationScreen.kt OnboardingViewModel.kt
      ui/map/     MapScreen.kt MapViewModel.kt ReportDetailsSheet.kt
      ui/search/  SearchScreen.kt SearchViewModel.kt
      ui/preview/ RoutePreviewScreen.kt RoutePreviewViewModel.kt RouteOptionsSheet.kt
      ui/nav/     NavigationScreen.kt NavigationViewModel.kt TurnSign.kt LaneRow.kt SpeedCluster.kt TripBar.kt
      ui/report/  ReportSheet.kt
      ui/settings/ SettingsScreen.kt ServersScreen.kt WhatWeSendScreen.kt SettingsViewModel.kt
    src/test/kotlin/org/privatenav/app/...    Robolectric + Compose UI tests
    src/test/resources/robolectric.properties  sdk=36
servers/community.json             bundled community list (repo root)
.github/workflows/android.yml      CI: ./gradlew check assembleDebug
```

---

### Task 1: Project scaffold, CI-able build, tracker and permission guards

**Files:**
- Create: everything under `android/` listed above except module sources; `android/app/src/main/kotlin/org/privatenav/app/MainActivity.kt` (empty Compose screen with text "Private Nav"), `PrivateNavApp.kt`; `android/core/src/main/kotlin/org/privatenav/core/Version.kt`; `servers/community.json` (one placeholder entry, see Task 3); `.github/workflows/android.yml`; `android/tools/check-apk.sh`; `.gitignore` additions (`android/**/build/`, `android/.gradle/`, `android/local.properties`, `android/keystore.properties`, `*.jks`, `*.keystore`).
- Test: `android/core/src/test/kotlin/org/privatenav/core/VersionTest.kt`, `android/app/src/test/kotlin/org/privatenav/app/SmokeTest.kt`

**Interfaces:**
- Produces: modules `:core` (Kotlin JVM, `org.privatenav.core`) and `:app` (`namespace`/`applicationId` `org.privatenav.app`); `object CoreVersion { const val NAME = "0.1.0" }`; Gradle tasks `:app:verifyNoTrackers` (runs as part of `check`); `tools/check-apk.sh <apk>`.

Build facts from the spike (do exactly this):
- Root `settings.gradle.kts`: `pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }`; `dependencyResolutionManagement` with `FAIL_ON_PROJECT_REPOS`, repositories `google()` then `maven(mirror)` if `providers.gradleProperty("privatenav.mavenCentralMirror")` is set, else `mavenCentral()`.
- Plugins: `com.android.application` 9.1.1 (AGP 9 has built-in Kotlin; do **not** apply `org.jetbrains.kotlin.android`), `org.jetbrains.kotlin.plugin.compose` 2.3.20, `org.jetbrains.kotlin.plugin.serialization` 2.3.20, `org.jetbrains.kotlin.jvm` 2.3.20 for `:core`.
- `:core`: `java { sourceCompatibility/targetCompatibility = 17 }`, `kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }`. Do **not** use `jvmToolchain(17)`: only JDK 21 is installed and toolchain download is off.
- `:app`: compileSdk 37, targetSdk 37, minSdk 26, `compileOptions { isCoreLibraryDesugaringEnabled = true; source/target 17 }` + `coreLibraryDesugaring(desugar_jdk_libs 2.1.5)` (Ferrostar fails the build without it), `buildFeatures { compose = true; buildConfig = true }`, `testOptions { unitTests { isIncludeAndroidResources = true } }`, `dependenciesInfo { includeInApk = false; includeInBundle = false }`.
- MapLibre: maplibre-compose pulls `org.maplibre.gl:android-sdk:13.0.2`, the Vulkan build, which adds `<uses-feature android.hardware.vulkan.version required="true">` and hides the app from many phones. Substitute it in `:app`: `configurations.all { resolutionStrategy.dependencySubstitution { substitute(module("org.maplibre.gl:android-sdk")).using(module("org.maplibre.gl:android-sdk-opengl:13.0.2")) } }`.
- Manifest: `xmlns:tools`; `<uses-permission android:name="android.permission.ACCESS_WIFI_STATE" tools:node="remove"/>` (added by MapLibre, unused); `android:allowBackup="false"`, `android:dataExtractionRules`, `android:fullBackupContent`, `android:networkSecurityConfig` (cleartext off; debug build overlay `src/debug/res/xml/network_security_config.xml` permits cleartext to `10.0.2.2` and `localhost` only).
- Dependencies for `:app` now: compose BOM, ui, material3, activity-compose, `com.stadiamaps.ferrostar:core|ui-compose|ui-maplibre:0.61.0`, `org.maplibre.compose:maplibre-compose-android:0.13.0`, OkHttp, `project(":core")`; tests: junit, robolectric, compose ui-test-junit4, `debugImplementation` ui-test-manifest, mockwebserver3, coroutines-test. `:core`: kotlinx-serialization-json, coroutines-core, okhttp; tests junit, mockwebserver3, coroutines-test.
- `app/src/test/resources/robolectric.properties`: `sdk=36` (Robolectric 4.18.1 has no SDK 37 image).

- [ ] **Step 1: Write the failing tests**

```kotlin
// core VersionTest
@Test fun versionIsSet() = assertEquals("0.1.0", CoreVersion.NAME)

// app SmokeTest (Robolectric)
@get:Rule val compose = createAndroidComposeRule<MainActivity>()
@Test fun launches() { compose.onNodeWithText("Private Nav").assertIsDisplayed() }
```

- [ ] **Step 2: Run to verify they fail**

Run: `cd android && ./gradlew :core:test :app:testDebugUnitTest`
Expected: FAIL (unresolved `CoreVersion` / `MainActivity`)

- [ ] **Step 3: Implement the scaffold** as described above, plus `verifyNoTrackers`: a task in `app/build.gradle.kts` that resolves `releaseRuntimeClasspath` and `debugRuntimeClasspath` (`incoming.resolutionResult.allComponents`) and fails naming any module whose group starts with one of: `com.google.android.gms`, `com.google.firebase`, `com.google.android.play`, `com.google.android.datatransport`, `com.crashlytics`, `io.sentry`, `com.bugsnag`, `com.mapbox`, `com.facebook`, `com.amplitude`, `com.segment`, `com.appsflyer`, `com.adjust`, `io.branch`, `com.stadiamaps.ferrostar:google-play-services`. `tasks.named("check") { dependsOn("verifyNoTrackers") }`.
  `tools/check-apk.sh <apk>`: runs `$ANDROID_HOME/build-tools/37.0.0/aapt2 dump permissions` and `dump badging`; exits non-zero if any `uses-permission` is outside {INTERNET, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE, FOREGROUND_SERVICE_LOCATION, POST_NOTIFICATIONS, WAKE_LOCK, `org.privatenav.app*.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`} or if badging contains `uses-feature: name='android.hardware.vulkan.version'`.
  CI `.github/workflows/android.yml`: on push/PR touching `android/**` or `servers/**`: checkout, `actions/setup-java` (temurin 21), `android-actions/setup-android`, `sdkmanager "platforms;android-37.0" "build-tools;37.0.0"`, `cd android && ./gradlew check assembleDebug`, then `tools/check-apk.sh app/build/outputs/apk/debug/app-debug.apk`.

- [ ] **Step 4: Run to verify**

Run: `cd android && ./gradlew check assembleDebug && tools/check-apk.sh app/build/outputs/apk/debug/app-debug.apk`
Expected: BUILD SUCCESSFUL; both tests pass; check-apk prints `OK`.
Then temporarily add `implementation("com.google.android.gms:play-services-location:21.3.0")`, run `./gradlew :app:verifyNoTrackers`, expect FAIL naming `com.google.android.gms:play-services-location`; remove it again.

- [ ] **Step 5: Commit**

```bash
git add android .github/workflows/android.yml servers/community.json .gitignore
git commit -m "android: Gradle scaffold, CI, tracker and permission guards"
```

---

### Task 2: Geometry and tiles (`:core` geo)

**Files:**
- Create: `core/src/main/kotlin/org/privatenav/core/geo/{LatLng,Geo,Polyline,Polyline6,Tile12,Coverage}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/geo/{GeoTest,PolylineTest,Tile12Test,CoverageTest}.kt`

**Interfaces:**
- Produces:
  - `@Serializable data class LatLng(val lat: Double, val lon: Double)`
  - `object Geo { fun distanceM(a: LatLng, b: LatLng): Double /* haversine, R=6_371_008.8 */; fun bearingDeg(a: LatLng, b: LatLng): Double /* 0..360 */; fun angleDiffDeg(a: Double, b: Double): Double /* 0..180 */; fun roundForReport(p: LatLng): LatLng /* 4 decimals, half-up */ }`
  - `fun decodePolyline6(encoded: String): List<LatLng>`
  - `data class Projection(val alongM: Double, val offsetM: Double, val segmentIndex: Int, val bearingDeg: Double)`
  - `class Polyline(val points: List<LatLng>) { val lengthM: Double; fun project(p: LatLng): Projection; fun pointAt(alongM: Double): LatLng; fun slice(fromM: Double, toM: Double): Polyline }` (local equirectangular projection per segment is enough)
  - `data class BBox(val minLon: Double, val minLat: Double, val maxLon: Double, val maxLat: Double) { fun contains(p: LatLng): Boolean; val center: LatLng }`
  - `data class Tile12(val x: Int, val y: Int) { val path: String /* "12/x/y" */; fun bbox(): BBox; companion object { fun of(p: LatLng): Tile12; fun covering(b: BBox): List<Tile12>; fun along(line: Polyline, stepM: Double = 100.0): Set<Tile12> } }` (Web Mercator, same formula as the hub's `geo.rs`)
  - `class Coverage(geojson: JsonObject) { val bbox: BBox; fun contains(p: LatLng): Boolean; fun fractionOutside(line: Polyline, stepM: Double = 100.0): Double }` (Polygon and MultiPolygon, `[lon, lat]`, holes honored, even-odd ray casting); `companion fun parse(geojson: JsonObject): Coverage?` returns null for any other `type` or malformed rings.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun distanceAtlantaToDecatur() = assertEquals(9_000.0, Geo.distanceM(LatLng(33.7490,-84.3880), LatLng(33.7748,-84.2963)), 300.0)
@Test fun roundsReportTo4Decimals() = assertEquals(LatLng(33.7491,-84.3880), Geo.roundForReport(LatLng(33.74905,-84.38804)))
@Test fun decodesPolyline6() = assertEquals(listOf(LatLng(38.5,-120.2), LatLng(40.7,-120.95), LatLng(43.252,-126.453)),
    decodePolyline6("_izlhA~rlgdF_{geC~ywl@_kwzCn`{nI"))
@Test fun projectsOntoLine() { val l = Polyline(listOf(LatLng(0.0,0.0), LatLng(0.0,0.01)))
    val p = l.project(LatLng(0.0001, 0.005)); assertEquals(556.6, p.alongM, 2.0); assertEquals(11.1, p.offsetM, 0.5); assertEquals(90.0, p.bearingDeg, 0.5) }
@Test fun tileMatchesHub() = assertEquals(Tile12(1087, 1540), Tile12.of(LatLng(40.7128, -74.0060)))   // hub test value
@Test fun tilePath() = assertEquals("12/1087/1540", Tile12(1087,1540).path)
@Test fun coverageWithHole() { /* square 0..1 with hole 0.4..0.6: contains(0.1,0.1)=true, contains(0.5,0.5)=false, contains(2,2)=false */ }
@Test fun multiPolygon() { /* two squares: point in second square -> true */ }
@Test fun rejectsPoint() = assertNull(Coverage.parse(buildJsonObject { put("type","Point") }))
@Test fun fractionOutside() { /* line half in, half out of square -> 0.5 ± 0.05 */ }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.geo.*'` — Expected: FAIL (unresolved references)
- [ ] **Step 3: Implement** the signatures above.
- [ ] **Step 4: Run** the same command — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: geometry, polyline6, zoom-12 tiles, coverage"`

---

### Task 3: Server info, discovery, community list, server choice

**Files:**
- Create: `core/.../server/{ServerInfo,Discovery,CommunityList,ServerRegistry,ServerHealth}.kt`; fixtures `core/src/test/resources/info.json` (copy of the hub's response shape incl. `services.segments` and `map_data`), `info-minimal.json` (Plan 1 hub: no `segments`, no `map_data`).
- Modify: `servers/community.json`; `app/build.gradle.kts` (copy `../../servers/community.json` into a generated assets dir via `androidComponents.onVariants { it.sources.assets?.addStaticSourceDirectory(...) }` or a `Copy` task wired with `addGeneratedSourceDirectory`).
- Test: `core/src/test/kotlin/org/privatenav/core/server/{ServerInfoTest,DiscoveryTest,CommunityListTest,ServerRegistryTest,ServerHealthTest}.kt`

**Interfaces:**
- Consumes: `Coverage`, `LatLng` (Task 2).
- Produces:
  - `@Serializable data class ServerInfo(val name: String, val version: String, val coverage: JsonObject, val services: Services, val privacy: Privacy, val source: String? = null, @SerialName("map_data") val mapData: MapData? = null)`; `@Serializable data class Services(val routing: String, val tiles: String, val search: String, val segments: String? = null)`; `@Serializable data class Privacy(@SerialName("access_logs") val accessLogs: Boolean, val accounts: Boolean)` (ignore unknown keys); `@Serializable data class MapData(val version: String, val state: String? = null)`.
  - `data class Server(val address: String /* normalized "https://host[:port]" */, val info: ServerInfo, val coverage: Coverage) { val hosts: Set<String> /* address host + hosts of all service URLs */; val logsOff: Boolean }`
  - `sealed interface CheckResult { data class Found(val server: Server) : CheckResult; data object Unreachable : CheckResult; data object NotPrivateNav : CheckResult; data object InvalidAddress : CheckResult }`
  - `class Discovery(private val client: OkHttpClient, private val allowCleartextLocal: Boolean = false) { fun normalize(address: String): String?; suspend fun check(address: String): CheckResult }` — GET `<address>/.well-known/private-nav`, body capped at 1 MiB, JSON must decode and `Coverage.parse` must succeed, all service URLs must be `https://` (or `http://` to `10.0.2.2`/`localhost` when `allowCleartextLocal`). Discovery uses a client that allows only the host being checked (Task 4's `HostAllowlist.single(host)`).
  - `@Serializable data class CommunityEntry(val name: String, val address: String, val area: String, val coverage: JsonObject)`; `fun parseCommunityList(json: String): List<CommunityEntry>` (drops entries whose coverage does not parse).
  - `class ServerRegistry(val servers: List<Server> /* order = user's order, first = primary */) { fun serverFor(p: LatLng?): Server? }` — `p == null` → primary; otherwise the first server (primary first) whose coverage contains `p`; none → null.
  - `class ServerHealth(private val failuresToMarkDown: Int = 2) { val reachable: StateFlow<Boolean>; fun onSuccess(); fun onFailure() }`
- `servers/community.json`: `[{"name":"Georgia Community","address":"https://georgia.privatenav.example","area":"Georgia, USA","coverage":{...simplified Georgia polygon, ≤ 30 points...}}]`. Add `servers/README.md` (JSON has no comments): what the file is, that entries need the owner's approval, and that the `.example` entry is a placeholder.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun parsesFullInfo() { val i = json.decodeFromString<ServerInfo>(res("info.json")); assertEquals("https://nav.example.org/segments", i.services.segments); assertFalse(i.privacy.accessLogs) }
@Test fun parsesPlan1Info() { val i = json.decodeFromString<ServerInfo>(res("info-minimal.json")); assertNull(i.services.segments); assertNull(i.mapData) }
@Test fun normalizesAddress() { assertEquals("https://nav.example.org", d.normalize("nav.example.org/")); assertNull(d.normalize("http://nav.example.org")); assertNull(d.normalize("not a host")) }
@Test fun foundServer() = runTest { server.enqueue(ok(res("info.json"))); val r = d.check(server.url("/").toString()) as CheckResult.Found
    assertEquals(setOf(server.hostName, "nav.example.org"), r.server.hosts) }   // MockWebServer + allowCleartextLocal = true
@Test fun unreachable() = runTest { server.close(); assertEquals(CheckResult.Unreachable, d.check(url)) }
@Test fun htmlIsNotPrivateNav() = runTest { server.enqueue(ok("<html>")); assertEquals(CheckResult.NotPrivateNav, d.check(url)) }
@Test fun rejectsInfoWithoutServices() = runTest { server.enqueue(ok("""{"name":"x","version":"1","coverage":{"type":"Polygon","coordinates":[]},"privacy":{"access_logs":false,"accounts":false}}""")); assertEquals(CheckResult.NotPrivateNav, d.check(url)) }
@Test fun rejectsCleartextServiceUrl() = runTest { /* services.routing = "http://evil.example" -> NotPrivateNav */ }
@Test fun logsOnIsStillFound() = runTest { /* access_logs true -> Found, server.logsOff == false */ }
@Test fun communityListDropsBadCoverage() = assertEquals(1, parseCommunityList(/* 2 entries, one Point */).size)
@Test fun bundledListParses() = assertTrue(parseCommunityList(File("../../servers/community.json").readText()).isNotEmpty())
@Test fun registryPrefersPrimaryThenOthers() { /* A covers x<1, B covers 1<x<2; serverFor(0.5)=A, (1.5)=B, (5)=null, (null)=A */ }
@Test fun healthNeedsTwoFailures() { h.onFailure(); assertTrue(h.reachable.value); h.onFailure(); assertFalse(h.reachable.value); h.onSuccess(); assertTrue(h.reachable.value) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.server.*'` — Expected: FAIL
- [ ] **Step 3: Implement** the interfaces above and the asset copy.
- [ ] **Step 4: Run** `./gradlew :core:test --tests 'org.privatenav.core.server.*' :app:assembleDebug && unzip -l app/build/outputs/apk/debug/app-debug.apk | grep assets/community.json` — Expected: PASS and the asset is listed.
- [ ] **Step 5: Commit** `git commit -m "core: server info, discovery, bundled community list, server choice"`

---

### Task 4: Network allowlist and the shared HTTP client

**Files:**
- Create: `core/.../net/{HostAllowlist,HttpClients}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/net/HttpClientsTest.kt`

**Interfaces:**
- Consumes: `Server.hosts` (Task 3).
- Produces:
  - `class HostAllowlist { fun set(hosts: Set<String>); fun allows(host: String): Boolean; companion object { fun single(host: String): HostAllowlist } }` (case-insensitive, exact host match, thread-safe)
  - `class BlockedHostException(host: String) : IOException("blocked host $host")`
  - `fun privateNavHttpClient(allowlist: HostAllowlist): OkHttpClient` — **network** interceptor (checks every hop, including redirects) throwing `BlockedHostException`; application interceptor sets `User-Agent: PrivateNav` and removes `Cookie`; `cookieJar(CookieJar.NO_COOKIES)`; no `cache`; connect 10 s, read 20 s, call 30 s. One instance per process (built in `AppGraph`, Task 13), shared by hub, search, discovery-after-choice, Ferrostar and MapLibre.

- [ ] **Step 1: Write the failing tests** (MockWebServer)

```kotlin
@Test fun allowsListedHost() { allow.set(setOf(server.hostName)); assertEquals(200, call("/").code) }
@Test fun blocksUnlistedHost() { allow.set(emptySet()); assertThrows(BlockedHostException::class.java) { call("/") } }
@Test fun blocksRedirectToOtherHost() { allow.set(setOf(server.hostName)); server.enqueue(MockResponse.Builder().code(302).addHeader("Location","http://other.invalid/x").build())
    assertThrows(BlockedHostException::class.java) { call("/") } }
@Test fun sendsFixedUserAgentAndNoCookies() { allow.set(setOf(server.hostName)); server.enqueue(MockResponse.Builder().addHeader("Set-Cookie","a=b").build()); call("/"); server.enqueue(ok("")); call("/")
    server.takeRequest(); val second = server.takeRequest(); assertEquals("PrivateNav", second.headers["User-Agent"]); assertNull(second.headers["Cookie"]) }
@Test fun allowlistUpdatesTakeEffect() { allow.set(emptySet()); assertThrows(...) { call("/") }; allow.set(setOf(server.hostName)); assertEquals(200, call("/").code) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.net.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: host allowlist and shared privacy-preserving HTTP client"`

---

### Task 5: Hub API client

**Files:**
- Create: `core/.../hub/{HubModels,HubClient}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/hub/HubClientTest.kt`

**Interfaces:**
- Consumes: `Tile12`, `LatLng`, `Geo.roundForReport` (Task 2).
- Produces:
  - `@Serializable enum class ReportType { @SerialName("crash") CRASH, @SerialName("police") POLICE, @SerialName("hazard") HAZARD, @SerialName("closed") CLOSED, @SerialName("construction") CONSTRUCTION, @SerialName("stalled") STALLED }`
  - `@Serializable enum class ReportSource { @SerialName("user") USER, @SerialName("official") OFFICIAL }`
  - `@Serializable data class Report(val id: String, val type: ReportType, val lat: Double, val lon: Double, val source: ReportSource, @SerialName("created_minute") val createdMinute: Long, @SerialName("last_confirmed_minute") val lastConfirmedMinute: Long) { val at: LatLng }`
  - `@Serializable data class SpeedItem(@SerialName("way_id") val wayId: Long, val index: Int, @SerialName("speed_kmh") val speedKmh: Double)`
  - `@Serializable data class TileSpeed(@SerialName("way_id") val wayId: Long, val index: Int, @SerialName("speed_kmh") val speedKmh: Int)`
  - `class HubException(val kind: Kind) : IOException() { enum class Kind { UNREACHABLE, RATE_LIMITED, REJECTED, NOT_FOUND, BAD_RESPONSE } }`
  - `class HubClient(private val http: OkHttpClient, private val baseUrl: String) { suspend fun reportsInTile(tile: Tile12): List<Report>; suspend fun submitReport(type: ReportType, at: LatLng): String; suspend fun vote(reportId: String, stillThere: Boolean); suspend fun submitSpeed(item: SpeedItem); suspend fun speedsInTile(tile: Tile12): List<TileSpeed> }`
  - Wire: `GET /v1/reports?tile=12/x/y`; `POST /v1/reports` body `{"type":"crash","lat":..,"lon":..}` (rounded here, whatever the caller passes) → 201 `{"id"}`; `POST /v1/reports/{id}/vote` `{"still_there":bool}` → 204, 404 → `NOT_FOUND`; `POST /v1/speeds` one object → 204, 400 → `REJECTED`; `GET /v1/speeds?tile=` → list, **404 → empty list** (a Plan 1 hub has no such route). 429 → `RATE_LIMITED`; IOException → `UNREACHABLE`; undecodable body → `BAD_RESPONSE`. Runs on `Dispatchers.IO`.

- [ ] **Step 1: Write the failing tests** (MockWebServer, recorded requests)

```kotlin
@Test fun submitRoundsAndSendsOnlyThreeFields() = runTest { server.enqueue(created("""{"id":"r1"}"""))
    assertEquals("r1", hub.submitReport(ReportType.CRASH, LatLng(33.749051, -84.388049)))
    val req = server.takeRequest(); assertEquals("/v1/reports", req.url.encodedPath)
    assertEquals(Json.parseToJsonElement("""{"type":"crash","lat":33.7491,"lon":-84.388}"""), Json.parseToJsonElement(req.body.utf8())) }
@Test fun listsByTile() = runTest { server.enqueue(ok("""[{"id":"a","type":"closed","lat":1.0,"lon":2.0,"source":"official","created_minute":10,"last_confirmed_minute":12}]"""))
    val r = hub.reportsInTile(Tile12(1,2)).single(); assertEquals(ReportSource.OFFICIAL, r.source); assertEquals("12/1/2", server.takeRequest().url.queryParameter("tile")) }
@Test fun voteBody() = runTest { server.enqueue(noContent()); hub.vote("a", false); assertEquals("""{"still_there":false}""", server.takeRequest().body.utf8()) }
@Test fun voteOnExpiredIsNotFound() = runTest { server.enqueue(code(404)); assertEquals(HubException.Kind.NOT_FOUND, assertThrows<HubException> { hub.vote("a", true) }.kind) }
@Test fun speedIsSingleObject() = runTest { server.enqueue(noContent()); hub.submitSpeed(SpeedItem(5, 0, 42.0)); assertEquals("""{"way_id":5,"index":0,"speed_kmh":42.0}""", server.takeRequest().body.utf8()) }
@Test fun speedsTile404IsEmpty() = runTest { server.enqueue(code(404)); assertEquals(emptyList<TileSpeed>(), hub.speedsInTile(Tile12(1,2))) }
@Test fun rateLimited() = runTest { server.enqueue(code(429)); assertEquals(HubException.Kind.RATE_LIMITED, assertThrows<HubException> { hub.reportsInTile(Tile12(1,2)) }.kind) }
@Test fun unreachable() = runTest { server.close(); assertEquals(HubException.Kind.UNREACHABLE, assertThrows<HubException> { hub.reportsInTile(Tile12(1,2)) }.kind) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.hub.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: hub API client"`

---

### Task 6: Report tiles with decoys, report repository, report flow with Undo

**Files:**
- Create: `core/.../reports/{TilePlanner,ReportRepository,ReportFlow,Ages}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/reports/{TilePlannerTest,ReportRepositoryTest,ReportFlowTest,AgesTest}.kt`

**Interfaces:**
- Consumes: `HubClient`, `Report`, `ReportType` (Task 5); `Tile12`, `Polyline`, `BBox` (Task 2); `ServerHealth` (Task 3).
- Produces:
  - `object TilePlanner { fun withDecoys(routeTiles: Set<Tile12>, random: Random): List<Tile12> }` — decoy count `max(3, ceil(n / 2))`, drawn without repeats from tiles inside the route tiles' bounding box expanded by 2 tiles on every side, excluding route tiles (fewer if not enough candidates); result = route tiles + decoys, shuffled with `random`.
  - `class ReportRepository(private val hub: () -> HubClient?, private val health: ServerHealth, private val nowMs: () -> Long, private val random: Random, private val maxAgeMs: Long = 180_000) { val reports: StateFlow<List<Report>>; val ownIds: StateFlow<Set<String>>; suspend fun refreshForRoute(route: Polyline); suspend fun refreshForViewport(view: BBox); fun addOwn(report: Report); fun clear() }` — route: `TilePlanner.withDecoys(Tile12.along(route))`; viewport: `Tile12.covering(view)` only when ≤ 16 tiles, no decoys (the tile server already sees the viewport). One `reportsInTile` call per tile, sequential, in planned order; a tile fetched less than `maxAgeMs` ago is not refetched; results merged by id across tiles; every success calls `health.onSuccess()`, every `UNREACHABLE` `health.onFailure()` and stops this refresh. Own reports (from `addOwn`) are shown until their TTL (120 min; 240 for `CLOSED`/`CONSTRUCTION`) even if the hub does not return them yet.
  - `class ReportFlow(private val scope: CoroutineScope, private val send: suspend (ReportType, LatLng) -> String, private val onSent: (Report) -> Unit, private val nowMinute: () -> Long) { val state: StateFlow<ReportFlowState>; fun open(at: LatLng); fun choose(type: ReportType); fun undo(); fun cancel() }`
  - `sealed interface ReportFlowState { data object Idle; data class Choosing(val at: LatLng); data class Pending(val type: ReportType, val at: LatLng); data class Sent(val type: ReportType); data object Canceled /* after Undo: "Report canceled" */; data class Failed(val type: ReportType) }` — `open` captures position; `Choosing` auto-cancels to `Idle` after 10 s; `choose` → `Pending` for exactly 5 s then calls `send` once; success → `Sent` (2 s, then `Idle`) and `onSent(Report(id, type, at rounded, USER, now, now))`; failure → `Failed` (3 s, then `Idle`), never retried; `undo` during `Pending` → `Canceled` (2 s, then `Idle`), `send` never called.
  - `fun reportAgeText(createdMinute: Long, lastConfirmedMinute: Long, nowMinute: Long): String` — "Reported 12 min ago. Last confirmed 4 min ago."; "just now" for ≤ 0 (clock skew); hours as "1 h 5 min"; omits the second sentence when equal.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun decoysAtLeastThree() { val t = TilePlanner.withDecoys(setOf(Tile12(100,100)), Random(1)); assertEquals(4, t.size); assertTrue(Tile12(100,100) in t) }
@Test fun decoysHalfOfRoute() { val route = (0 until 10).map { Tile12(100+it, 100) }.toSet(); val t = TilePlanner.withDecoys(route, Random(2))
    assertEquals(15, t.size); assertTrue(t.containsAll(route)); assertTrue(t.filterNot { it in route }.all { it.x in 98..111 && it.y in 98..102 }) }
@Test fun decoysShuffled() { /* for 10 seeds, the first element is not always a route tile */ }
@Test fun oneRequestPerTile() = runTest { /* fake HubClient via MockWebServer dispatcher counting /v1/reports?tile=; refreshForRoute(line spanning 2 tiles) -> 5 requests, each with exactly one tile param, no request carries a route shape */ }
@Test fun cachedTilesNotRefetched() = runTest { /* refresh twice within 180 s -> second refresh makes 0 requests */ }
@Test fun mergesById() = runTest { /* same report returned by two tiles -> appears once */ }
@Test fun ownReportShownUntilTtl() = runTest { /* addOwn(crash at minute 0); hub returns []; reports contains it at minute 119, not at 121 */ }
@Test fun unreachableMarksHealth() = runTest { /* two refreshes against a closed server -> health.reachable false */ }
@Test fun undoSendsNothing() = runTest { flow.open(p); flow.choose(CRASH); advanceTimeBy(4_000); flow.undo(); advanceTimeBy(10_000); assertEquals(0, sendCalls); assertEquals(ReportFlowState.Idle, flow.state.value) }
@Test fun sendsAfterFiveSeconds() = runTest { flow.open(p); flow.choose(POLICE); advanceTimeBy(4_999); assertEquals(0, sendCalls); advanceTimeBy(2); assertEquals(1, sendCalls) }
@Test fun usesPositionAtOpen() = runTest { flow.open(LatLng(1.0,1.0)); /* caller moves */ flow.choose(HAZARD); advanceTimeBy(5_001); assertEquals(LatLng(1.0,1.0), sentAt) }
@Test fun choosingTimesOut() = runTest { flow.open(p); advanceTimeBy(10_001); assertEquals(ReportFlowState.Idle, flow.state.value); assertEquals(0, sendCalls) }
@Test fun failedSendReportsFailureOnce() = runTest { send = { _, _ -> throw HubException(UNREACHABLE) }; flow.open(p); flow.choose(CRASH); advanceTimeBy(5_001)
    assertEquals(ReportFlowState.Failed(CRASH), flow.state.value); advanceTimeBy(60_000); assertEquals(1, sendCalls) }
@Test fun ageText() { assertEquals("Reported 12 min ago. Last confirmed 4 min ago.", reportAgeText(88, 96, 100)); assertEquals("Reported just now.", reportAgeText(101, 101, 100)) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.reports.*'` — Expected: FAIL
- [ ] **Step 3: Implement.** Core exposes state only; the UI copy for each state is in Task 20.
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: tile planner with decoys, report repository, report flow with undo"`

---

### Task 7: Speed sharing pipeline and traffic classification

**Files:**
- Create: `core/.../speeds/{SegmentTiles,SegmentMatcher,SpeedSampler,SpeedUploadQueue,Traffic}.kt`, `core/.../nav/Odometer.kt`; fixture `core/src/test/resources/segment-tile.json`
- Test: `core/src/test/kotlin/org/privatenav/core/speeds/{SegmentTilesTest,SegmentMatcherTest,SpeedSamplerTest,SpeedUploadQueueTest,TrafficTest}.kt`, `core/.../nav/OdometerTest.kt`

**Interfaces:**
- Consumes: `Polyline`, `decodePolyline6`, `Tile12`, `Geo` (Task 2); `SpeedItem`, `TileSpeed`, `HubClient` (Task 5).
- Produces:
  - `data class Fix(val at: LatLng, val speedMps: Double?, val courseDeg: Double?, val accuracyM: Double, val timeMs: Long)`
  - `data class SegmentId(val wayId: Long, val index: Int)`; `data class Segment(val id: SegmentId, val roadClass: String, val line: Polyline)`
  - `@Serializable data class SegmentTile(val version: String, val segments: List<Entry>) { @Serializable data class Entry(val w: Long, val i: Int, val c: String, val g: String) }`
  - `class SegmentTileCache(private val http: OkHttpClient, private val maxTiles: Int = 64) { suspend fun segments(base: String, version: String, tile: Tile12): List<Segment> }` — GET `<base>/<version>/12/<x>/<y>.json` (`Accept-Encoding: gzip` handled by OkHttp); 404 → empty; in-memory LRU, keyed by version+tile (files are immutable per version).
  - `object SegmentMatcher { fun match(fix: Fix, candidates: List<Segment>): Segment? }` — candidates within 20 m (`project().offsetM`), course within 45° of the segment bearing at the projection (segments are directed), nearest wins; null when `speedMps == null || < 1.0`, `courseDeg == null`, or `accuracyM > 25`.
  - `class Odometer { val meters: Double; fun onFix(fix: Fix) }` — adds distance between consecutive fixes with accuracy ≤ 25 m; ignores jumps implying > 70 m/s.
  - `data class CompletedSegment(val id: SegmentId, val speedKmh: Double, val passedAtOdometerM: Double, val passedAtMs: Long)`
  - `class SpeedSampler { fun onFix(fix: Fix, matched: Segment?, odometerM: Double): CompletedSegment? }` — collects `speedMps` samples while matched to the same segment; when the match changes (or becomes null), emits the finished one if it has ≥ 3 samples and covered ≥ 50 % of its length (first to last projection); a gap > 10 s between fixes, or a fix with accuracy > 25 m, discards the current segment without emitting. Speed = mean of samples × 3.6, rounded to 0.1.
  - `class SpeedUploadQueue(private val scope: CoroutineScope, private val random: Random, private val nowMs: () -> Long, private val canSend: () -> Boolean /* sharing on && inside coverage && navigating */, private val send: suspend (SpeedItem) -> Unit) { fun tripStarted(); fun onCompleted(c: CompletedSegment); fun onOdometer(meters: Double); fun tripEnded(); val pendingCount: Int }`
    Rules: drop if `c.passedAtOdometerM < 500`; due time = `c.passedAtMs + random(30_000..300_000)`; at due time send only if `odometer − passedAtOdometerM ≥ 500`, otherwise wait until that is true; drop if `now − passedAtMs > 900_000` (15 min, the hub's window) or `canSend()` is false at send time; `tripEnded()` drops everything pending; each item is its own `send` call (its own HTTP request); a failed send drops the item (no retry).
  - `enum class TrafficLevel { SLOW, JAM }`; `object TrafficClassifier { val freeFlowKmh: Map<String, Int>; fun level(roadClass: String, speedKmh: Int): TrafficLevel? }` — free flow: motorway 100, trunk 90, primary 70, secondary 60, tertiary 50, unclassified 45, residential 35, other 25; ratio < 0.4 → JAM, < 0.7 → SLOW, else null.
  - `data class TrafficLine(val line: Polyline, val level: TrafficLevel)`; `fun trafficLines(segments: List<Segment>, speeds: List<TileSpeed>): List<TrafficLine>`

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun parsesSegmentTile() { val segs = cacheParse(res("segment-tile.json")); assertEquals(SegmentId(100, 0), segs.first().id); assertEquals("residential", segs.first().roadClass) }
@Test fun matchesDirectedSegment() { /* eastbound segment; fix 5 m off, course 92 -> match; course 270 -> null; 30 m off -> null */ }
@Test fun noMatchWhenStopped() = assertNull(SegmentMatcher.match(fix(speed = 0.5), listOf(seg)))
@Test fun emitsAfterLeavingSegment() { /* 5 fixes along seg A at 10 m/s then one on B -> CompletedSegment(A, 36.0, ...) */ }
@Test fun ignoresInaccurateFixesAndGaps() { /* fixes on A with one 300 m-accuracy fix -> nothing emitted for A; fixes on A with a 15 s gap -> nothing emitted */ }
@Test fun needsHalfTheSegment() { /* 3 samples covering 30 % -> null */ }
@Test fun dropsFirst500m() = runTest { q.tripStarted(); q.onCompleted(done(odo = 400.0)); advanceTimeBy(400_000); assertEquals(0, sent.size) }
@Test fun delayIsBetween30sAnd5min() = runTest { /* 50 items, odometer far ahead; record send times - passedAt: all in [30_000, 300_000], min < 60_000, max > 270_000 */ }
@Test fun oneRequestPerItem() = runTest { /* 3 items -> send called 3 times with one SpeedItem each */ }
@Test fun holdsUntil500mDriven() = runTest { q.onCompleted(done(odo = 1_000.0, at = 0)); q.onOdometer(1_200.0); advanceTimeBy(301_000); assertEquals(0, sent.size); q.onOdometer(1_500.0); runCurrent(); assertEquals(1, sent.size) }
@Test fun tripEndDropsLast500m() = runTest { q.onCompleted(done(odo = 5_000.0)); q.onOdometer(5_300.0); q.tripEnded(); advanceTimeBy(600_000); assertEquals(0, sent.size) }
@Test fun respectsSharingSwitch() = runTest { canSend = false; /* due item */ advanceTimeBy(301_000); assertEquals(0, sent.size) }
@Test fun dropsAfter15Minutes() = runTest { /* odometer never advances 500 m for 16 min -> dropped, pendingCount 0 */ }
@Test fun sendFailureDropsItem() = runTest { send = { throw HubException(UNREACHABLE) }; /* due item */ advanceTimeBy(301_000); assertEquals(1, attempts); assertEquals(0, q.pendingCount) }
@Test fun odometerIgnoresJumps() { /* two fixes 1 km apart 1 s apart -> meters unchanged */ }
@Test fun trafficLevels() { assertEquals(TrafficLevel.JAM, TrafficClassifier.level("residential", 10)); assertEquals(TrafficLevel.SLOW, TrafficClassifier.level("primary", 40)); assertNull(TrafficClassifier.level("primary", 60)) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.speeds.*' --tests 'org.privatenav.core.nav.OdometerTest'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: unlinkable speed sharing pipeline and traffic classification"`

---

### Task 8: Valhalla request options (route options, multi-stop, closures)

**Files:**
- Create: `core/.../routing/{RouteOptions,ValhallaOptions,Closures}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/routing/ValhallaOptionsTest.kt`, `ClosuresTest.kt`

**Interfaces:**
- Consumes: `LatLng`, `Polyline` (Task 2); `Report`, `ReportType` (Task 5).
- Produces:
  - `@Serializable data class RouteOptions(val avoidTolls: Boolean = false, val avoidHighways: Boolean = false, val avoidFerries: Boolean = false)`
  - `enum class Units { MILES, KILOMETERS }` in `core/.../settings/Settings.kt` (this task creates the file; Task 13 adds the rest)
  - `object ValhallaOptions { const val MAX_STOPS = 5; fun build(options: RouteOptions, closures: List<LatLng>, units: Units, stopCount: Int): JsonObject }` — keys merged by Ferrostar into its request (it already sets `format`, `costing`, `locations`, `banner_instructions`, `voice_instructions`, speed-limit `filters`): `"costing_options": {"auto": {"use_tolls": 0.0|0.5, "use_highways": 0.0|1.0, "use_ferry": 0.0|0.5}}` (avoid → 0.0, otherwise Valhalla's defaults), `"date_time": {"type": 0}`, `"units": "miles"|"kilometers"`, `"language": "en-US"`, `"alternates": 2` only when `stopCount == 1` (Valhalla gives no alternates with intermediate stops), `"exclude_polygons"` only when closures exist: one closed square ring per closure, half-size 0.0003° latitude and `0.0003 / cos(lat)` longitude, `[lon, lat]` order, 5 points, first == last.
  - `fun closuresOn(route: Polyline, reports: List<Report>, withinM: Double = 40.0): List<LatLng>` — `CLOSED` reports (user and official) with `route.project(r.at).offsetM ≤ withinM`.
  - `fun reportsOn(route: Polyline, reports: List<Report>, withinM: Double = 40.0): Map<ReportType, Int>` (for route cards).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun defaultsSingleStop() { val o = ValhallaOptions.build(RouteOptions(), emptyList(), Units.MILES, 1)
    assertEquals(JsonPrimitive(0), o["date_time"]!!.jsonObject["type"]); assertEquals(JsonPrimitive(2), o["alternates"]); assertEquals(JsonPrimitive("miles"), o["units"]); assertNull(o["exclude_polygons"])
    assertEquals(0.5, o.auto("use_tolls"), 0.0); assertEquals(1.0, o.auto("use_highways"), 0.0); assertEquals(0.5, o.auto("use_ferry"), 0.0) }
@Test fun avoidAll() { val o = ValhallaOptions.build(RouteOptions(true, true, true), emptyList(), Units.KILOMETERS, 1); listOf("use_tolls","use_highways","use_ferry").forEach { assertEquals(0.0, o.auto(it), 0.0) } }
@Test fun noAlternatesWithStops() = assertNull(ValhallaOptions.build(RouteOptions(), emptyList(), Units.MILES, 3)["alternates"])
@Test fun closureSquare() { val ring = ValhallaOptions.build(RouteOptions(), listOf(LatLng(60.0, 10.0)), Units.MILES, 1)["exclude_polygons"]!!.jsonArray.single().jsonArray
    assertEquals(5, ring.size); assertEquals(ring.first(), ring.last()); assertEquals(10.0006, ring.maxOf { it.jsonArray[0].jsonPrimitive.double }, 1e-6); assertEquals(60.0003, ring.maxOf { it.jsonArray[1].jsonPrimitive.double }, 1e-6) }
@Test fun closuresNearRouteOnly() { /* closed 20 m off -> included; closed 100 m off -> excluded; crash 5 m off -> excluded */ }
@Test fun reportCounts() { /* 2 crashes + 1 police near route -> {CRASH=2, POLICE=1} */ }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.routing.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: Valhalla options for avoid settings, stops and closures"`

---

### Task 9: Ferrostar routing integration and GPS-only location

**Files:**
- Create: `app/.../location/{GpsLocationProvider,LocationPermission}.kt`, `app/.../routing/{PrivateNavRouteProvider,NavigationEngine,FerrostarMapping}.kt`
- Test: `app/src/test/kotlin/org/privatenav/app/routing/FerrostarMappingTest.kt`, `app/src/test/kotlin/org/privatenav/app/location/GpsLocationProviderTest.kt`

**Interfaces:**
- Consumes: `ValhallaOptions`, `RouteOptions`, `Units` (Task 8); `privateNavHttpClient` (Task 4); `Polyline`, `LatLng` (Task 2).
- Produces:
  - `class GpsLocationProvider(context: Context) : NavigationLocationProviding` (Ferrostar interface: `suspend fun lastLocation(): Location?`, `fun locationUpdates(intervalMillis: Long): Flow<Location>`) — `LocationManager.GPS_PROVIDER` only; emits nothing when GPS is off; `val gpsEnabled: StateFlow<Boolean>` from `LocationManager.isProviderEnabled` + `PROVIDERS_CHANGED_ACTION`.
  - `object LocationPermission { fun granted(context: Context): Boolean /* FINE */; val requestSet: Array<String> /* FINE, COARSE, + POST_NOTIFICATIONS on API 33+ */ }`
  - `class PrivateNavRouteProvider(private val http: OkHttpClient, private val endpoint: () -> String?, private val optionsJson: (stopCount: Int) -> String) : CustomRouteProvider` — per call: `RouteAdapter.fromWellKnownRouteProvider(WellKnownRouteProvider.Valhalla(endpoint, "auto", optionsJson(waypoints.size)))`, `generateRequest(userLocation, waypoints)` → must be `RouteRequest.HttpPost` → POST with OkHttp → `adapter.parseResponse(bytes)`. Null endpoint → throws `NoRouterException`. Options are read per call, so reroutes always use current closures and settings.
  - `data class RouteSummary(val route: Route, val durationS: Double, val distanceM: Double, val line: Polyline, val viaName: String?)`
  - `data class DriveState(val cue: ManeuverCue?, val distanceToManeuverM: Double?, val street: String?, val lanes: List<Lane>, val remainingS: Double?, val remainingM: Double?, val speedKmh: Double?, val limitKmh: Double?, val offRoute: Boolean, val arrived: Boolean, val alongM: Double?)`; `data class Lane(val directions: List<String>, val active: Boolean, val activeDirection: String?)`
  - `fun Route.toSummary(): RouteSummary`; `fun NavigationUiState.toDriveState(units: Units): DriveState` (speed limit from `currentAnnotation?.speedLimit`, converted to km/h; lanes from `visualInstruction.subContent.laneInfo`; cue from `visualInstruction.primaryContent` maneuver type/modifier, roundabout exit from the current step)
  - In `core/.../voice/ManeuverCue.kt` (used by Task 12): `enum class CueManeuver { TURN, CONTINUE, MERGE, ON_RAMP, OFF_RAMP, FORK, END_OF_ROAD, ROUNDABOUT, ARRIVE, DEPART, OTHER }`; `enum class CueModifier { UTURN, SHARP_RIGHT, RIGHT, SLIGHT_RIGHT, STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT }`; `data class ManeuverCue(val maneuver: CueManeuver, val modifier: CueModifier?, val roundaboutExit: Int? = null, val finalArrival: Boolean = true)`; `fun LatLng.toFerrostar(): GeographicCoordinate`; `fun List<LatLng>.toWaypoints(): List<Waypoint>` (all `WaypointKind.BREAK`).
  - `class NavigationEngine(context: Context, http: OkHttpClient, location: GpsLocationProvider, routerEndpoint: () -> String?, optionsJson: (stopCount: Int) -> String, insideCoverage: () -> Boolean)` with `val core: FerrostarCore`, `val viewModel: DefaultNavigationViewModel`, `suspend fun routes(from: Location, stops: List<LatLng>): List<RouteSummary>`, `fun start(route: RouteSummary)`, `fun replace(route: RouteSummary)`, `fun stop()`. Builds `FerrostarCore(customRouteProvider = PrivateNavRouteProvider(...), httpClient = http.toOkHttpClientProvider(), locationProvider = location, navigationControllerConfig = NavigationControllerConfig(WaypointAdvanceMode.WaypointWithinRange(100.0), stepAdvanceDistanceEntryAndExit(30u, 5u, 32u), stepAdvanceDistanceToEndOfStep(10u, 32u), RouteDeviationTracking.StaticThreshold(15u, 50.0), CourseFiltering.SNAP_TO_ROUTE), foregroundServiceManager = FerrostarForegroundServiceManager(context, DefaultForegroundNotificationBuilder(context)))`, `minimumTimeBeforeRecalculation = 5.seconds`. `deviationHandler`: inside coverage → `CorrectiveAction.GetNewRoutes(remainingWaypoints)`, outside → `CorrectiveAction.NoAction` (no reroute outside the area). `alternativeRouteProcessor`: while recalculating after deviation, `replaceRoute(routes.first())`; otherwise ignore (faster routes are offered by Task 19, never switched silently). Annotation publisher: `valhallaExtendedOSRMAnnotationPublisher()`.
  - Manifest additions: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS`.
- Note: Ferrostar's Rust core runs through JNA and **cannot load in JVM/Robolectric tests** (verified: `UnsatisfiedLinkError: libjnidispatch.so`). uniffi records and enums (`Route`, `GeographicCoordinate`, `VisualInstruction`, ...) are plain Kotlin classes and *can* be constructed in tests. So test the mapping functions with hand-built records; `PrivateNavRouteProvider` and `NavigationEngine` are verified by compiling and by the device checks.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun routeSummary() { val r = route(distance = 9_900.0, duration = 840.0, geometry = listOf(c(0.0,0.0), c(0.0,0.01)), firstStepRoad = "Ponce de Leon Ave")
    val s = r.toSummary(); assertEquals(840.0, s.durationS, 0.0); assertEquals("Ponce de Leon Ave", s.viaName); assertEquals(2, s.line.points.size) }
@Test fun driveStateFromUiState() { /* NavigationUiState with visual instruction turn/right, distance 152.4, lanes [left(false), right(true active "right")], limit 35 mph annotation, speed 15.6 m/s
    -> cue TURN/RIGHT, lanes.size 2, lanes[1].active, limitKmh 56.3±0.1, speedKmh 56.2±0.1 */ }
@Test fun noLimitWhenMissing() { /* annotation null -> limitKmh null */ }
@Test fun stopsAreBreakWaypoints() = assertTrue(listOf(LatLng(1.0,2.0), LatLng(3.0,4.0)).toWaypoints().all { it.kind == WaypointKind.BREAK })
@Test fun gpsOnlyProvider() { /* Robolectric ShadowLocationManager: set GPS and NETWORK last known; lastLocation() returns the GPS one; with GPS disabled returns null and gpsEnabled false */ }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.routing.*' --tests 'org.privatenav.app.location.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same plus `./gradlew :app:assembleDebug` — Expected: PASS, BUILD SUCCESSFUL
- [ ] **Step 5: Commit** `git commit -m "app: Ferrostar routing via Valhalla, GPS-only location"`

---

### Task 10: Trip logic: coverage edge, "Still there?", prompt arbiter, faster route, rechecks

**Files:**
- Create: `core/.../nav/{CoverageTracker,StillThere,PromptArbiter,FasterRoute,RecheckPolicy}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/nav/{CoverageTrackerTest,StillThereTest,PromptArbiterTest,FasterRouteTest,RecheckPolicyTest}.kt`

**Interfaces:**
- Consumes: `Coverage`, `Polyline` (Task 2); `Report` (Task 5); `TrafficLine` (Task 7); `closuresOn` (Task 8).
- Produces:
  - `enum class CoverageEvent { LEFT, RETURNED }`; `class CoverageTracker(private val coverage: Coverage, private val confirmFixes: Int = 3) { val inside: Boolean; fun update(p: LatLng): CoverageEvent? }` — state flips only after `confirmFixes` consecutive fixes on the other side; starts with the first fix's side, no event for it.
  - `object StillThere { const val AHEAD_M = 482.8 /* 0.3 mi */; fun candidate(route: Polyline, alongM: Double, reports: List<Report>, asked: Set<String>, ownIds: Set<String>): Pair<Report, Double /* report alongM */>? }` — user-source only (official never asked), not asked this trip, not the user's own, offset ≤ 30 m, ahead by (0, 482.8] m; nearest ahead wins.
  - `enum class PromptKind(val priority: Int) { LEFT_AREA(3), STILL_THERE(2), FASTER_ROUTE(1) }`; `sealed interface Prompt { val kind: PromptKind; data class LeftArea(val serverName: String); data class StillThere(val report: Report, val reportAlongM: Double); data class FasterRoute(val route: RouteChoice, val savesMin: Int, val reason: FasterReason) }` with `data class RouteChoice(val id: String)` (opaque handle; the app maps it to a `RouteSummary`).
  - `class PromptArbiter(private val nowMs: () -> Long, private val timeoutMs: Long = 10_000, private val quietBeforeManeuverM: Double = 300.0) { val current: StateFlow<Prompt?>; fun offer(p: Prompt); fun answer(); fun tick(distanceToManeuverM: Double?, alongM: Double?) }` — one shown at a time; nothing shown while `distanceToManeuverM < 300`; a waiting higher-priority prompt is shown before lower ones; an already-shown prompt is not preempted (except LEFT_AREA preempts anything); a waiting `StillThere` whose `reportAlongM < alongM` is dropped; a shown prompt with no answer for 10 s is removed (`answer()` not called = nothing sent / keep route); duplicate offers of the same kind+subject are ignored.
  - `enum class FasterReason { CLOSURE, CRASH, TRAFFIC }`; `object FasterRoute { const val MIN_SAVING_S = 180.0; fun evaluate(currentRemainingS: Double, candidateS: Double, currentClosures: Int, candidateClosures: Int, currentCrashes: Int): Pair<Int /* saves min, rounded */, FasterReason>? }` — offer when saving ≥ 180 s, or when the current route has a closure and the candidate has none (any saving); reason CLOSURE if current has closures, else CRASH if current has crashes, else TRAFFIC.
  - `class RecheckPolicy(private val nowMs: () -> Long, private val minIntervalMs: Long = 180_000) { fun shouldRecheck(newClosureOnRoute: Boolean, newCrashOnRoute: Boolean, slowOnRouteM: Double, inside: Boolean, reachable: Boolean): Boolean; fun markChecked() }` — only inside coverage with the server reachable, at most every 3 min, and only when something changed: a new closure or crash report on the remaining route, or ≥ 500 m of the remaining route in SLOW/JAM traffic not seen at the last check. (A recheck is a route request from the current position; limiting them limits what the router sees.)

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun coverageNeedsThreeFixes() { val t = CoverageTracker(square); t.update(inside); assertNull(t.update(outside)); assertNull(t.update(outside)); assertEquals(CoverageEvent.LEFT, t.update(outside)); assertEquals(null, t.update(outside)) }
@Test fun coverageReturn() { /* after LEFT, 3 inside fixes -> RETURNED */ }
@Test fun stillThereAhead() { /* user crash 10 m off route, 400 m ahead -> candidate; 500 m ahead -> null; behind -> null */ }
@Test fun stillThereSkipsOfficialOwnAsked() { /* official, own id, asked id -> null each */ }
@Test fun arbiterPriority() { a.offer(faster); a.offer(stillThere); a.tick(1_000.0, 0.0); assertEquals(PromptKind.STILL_THERE, a.current.value!!.kind) }
@Test fun leftAreaPreempts() { a.offer(stillThere); a.tick(1_000.0, 0.0); a.offer(leftArea); a.tick(1_000.0, 0.0); assertEquals(PromptKind.LEFT_AREA, a.current.value!!.kind) }
@Test fun quietNearManeuver() { a.offer(faster); a.tick(250.0, 0.0); assertNull(a.current.value); a.tick(800.0, 50.0); assertNotNull(a.current.value) }
@Test fun staleStillThereDropped() { a.offer(stillThere(reportAlongM = 400.0)); a.tick(100.0, 0.0); a.tick(100.0, 450.0); a.tick(1_000.0, 450.0); assertNull(a.current.value) }
@Test fun timesOutAfter10s() { a.offer(faster); a.tick(1_000.0, 0.0); now += 10_001; a.tick(1_000.0, 0.0); assertNull(a.current.value) }
@Test fun fasterNeeds3Min() { assertNull(FasterRoute.evaluate(1_000.0, 830.0, 0, 0, 0)); assertEquals(3 to FasterReason.TRAFFIC, FasterRoute.evaluate(1_000.0, 820.0, 0, 0, 0)) }
@Test fun fasterAvoidsClosureAnySaving() = assertEquals(0 to FasterReason.CLOSURE, FasterRoute.evaluate(1_000.0, 1_010.0, 1, 0, 0))
@Test fun recheckRules() { assertFalse(p.shouldRecheck(false, false, 0.0, true, true)); assertTrue(p.shouldRecheck(true, false, 0.0, true, true)); p.markChecked()
    assertFalse(p.shouldRecheck(true, false, 0.0, true, true)); now += 180_001; assertTrue(p.shouldRecheck(false, false, 600.0, true, true)); assertFalse(p.shouldRecheck(true, true, 900.0, false, true)) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.nav.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: coverage edge, still-there, prompt arbiter, faster route, recheck policy"`

---

### Task 11: Speed limit and overspeed alert

**Files:**
- Create: `core/.../nav/Overspeed.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/nav/OverspeedTest.kt`

**Interfaces:**
- Consumes: `Units` (Task 8).
- Produces:
  - `enum class OverspeedMode { OFF, VISUAL, VISUAL_AND_TONE }`
  - `data class OverspeedState(val over: Boolean, val playTone: Boolean)`
  - `class OverspeedMonitor(private val units: () -> Units, private val mode: () -> OverspeedMode) { fun update(speedKmh: Double?, limitKmh: Double?, nowMs: Long): OverspeedState }` — margin 8.05 km/h (5 mph) for MILES, 8 km/h for KILOMETERS; `over` after speed > limit + margin for ≥ 3 s; `playTone` true exactly once per episode and only in `VISUAL_AND_TONE`; episode ends after 10 s at or below limit + margin; null speed or limit → not over (no limit sign = no alert, never a guess); `OFF` → never over.
  - `fun displaySpeed(kmh: Double, units: Units): Int` (rounded mph or km/h).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun needsThreeSeconds() { assertFalse(m.update(70.0, 56.3, 0).over); assertFalse(m.update(70.0, 56.3, 2_999).over); assertTrue(m.update(70.0, 56.3, 3_000).over) }
@Test fun toneOncePerEpisode() { m.update(70.0, 56.3, 0); assertTrue(m.update(70.0, 56.3, 3_000).playTone); assertFalse(m.update(70.0, 56.3, 4_000).playTone) }
@Test fun episodeEndsAfter10sBelow() { /* over, then below at 5_000..15_001 -> over false; over again 3 s later -> playTone true again */ }
@Test fun withinMarginIsFine() = assertFalse(m.update(64.0, 56.3, 10_000).over)   // 56.3 + 8.05 = 64.35
@Test fun noLimitNoAlert() = assertFalse(m.update(200.0, null, 10_000).over)
@Test fun visualModeNoTone() { mode = VISUAL; m.update(90.0, 50.0, 0); val s = m.update(90.0, 50.0, 3_000); assertTrue(s.over); assertFalse(s.playTone) }
@Test fun displaysMph() = assertEquals(35, displaySpeed(56.3, Units.MILES))
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.nav.OverspeedTest'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "core: overspeed monitor"`

---

### Task 12: Voice guidance: clip ids, phrase assembler, clip player, placeholder clips

**Files:**
- Create: `android/voice/clip-ids.txt`, `android/tools/make_placeholder_clips.py`, `core/.../voice/{ClipIds,PhraseAssembler}.kt`, `app/.../voice/{ClipPlayer,AssetClipPlayer,ClipInstructionObserver}.kt`, generated `app/src/main/assets/voice/placeholder/*.wav` (committed)
- Test: `core/src/test/kotlin/org/privatenav/core/voice/PhraseAssemblerTest.kt`, `app/src/test/kotlin/org/privatenav/app/voice/{AssetClipsTest,ClipInstructionObserverTest}.kt`

**Interfaces:**
- Consumes: `ReportType` (Task 5), `Units` (Task 8), `ManeuverCue`/`CueManeuver`/`CueModifier` (Task 9).
- Produces:
  - `object ClipIds { val ALL: Set<String> }` — exactly the lines of `android/voice/clip-ids.txt`:
    maneuvers `turn_left turn_right turn_slight_left turn_slight_right turn_sharp_left turn_sharp_right make_uturn continue_straight keep_left keep_right take_exit_left take_exit_right merge_left merge_right merge at_end_turn_left at_end_turn_right roundabout_exit_1 … roundabout_exit_8 arrived arrived_at_stop`;
    distances `in_500_feet in_1000_feet in_quarter_mile in_half_mile in_1_mile in_2_miles in_100_meters in_200_meters in_300_meters in_500_meters in_1_kilometer in_2_kilometers`;
    alerts `crash_reported_ahead police_reported_ahead hazard_reported_ahead road_closed_ahead construction_ahead stalled_car_ahead still_there rerouting left_area back_in_area faster_route_found overspeed_tone report_sent_tone`.
  - `enum class VoiceMode { ALL, ALERTS_ONLY, OFF }`
  - `object PhraseAssembler { fun maneuver(cue: ManeuverCue, distanceM: Double?, units: Units): List<String>; fun hazardAhead(type: ReportType): List<String>; fun stillThere(type: ReportType): List<String> /* hazardAhead + "still_there" */; fun rerouting(): List<String>; fun leftArea(): List<String>; fun backInArea(): List<String>; fun overspeed(): List<String> }` — order is maneuver then distance ("Turn left in 500 feet" = `[turn_left, in_500_feet]`); distance snaps to the nearest clip value (feet/miles for MILES: 152.4, 304.8, 402.3, 804.7, 1609.3, 3218.7 m; meters for KILOMETERS: 100, 200, 300, 500, 1000, 2000 m) when within ±25 %, else no distance clip; `distanceM == null` or < 60 → maneuver only; `DEPART` and `OTHER` → empty; `ARRIVE` → `arrived` (final) or `arrived_at_stop`; roundabout exits > 8 → empty list (rare; the turn sign still shows it). Fork → keep_left/right; off ramp → take_exit_left/right; on ramp and merge → merge_left/right/merge; end of road → at_end_turn_left/right; turn with STRAIGHT → continue_straight; UTURN → make_uturn.
  - `fun interface ClipPlayer { fun play(clips: List<String>) }` plus `interface ControllableClipPlayer : ClipPlayer { fun stop(); val muted: StateFlow<Boolean>; fun setMuted(m: Boolean) }`
  - `class AssetClipPlayer(context: Context, voiceDir: String = "voice/placeholder") : ControllableClipPlayer` — plays clips back to back (one `MediaPlayer` per clip from `assets/<voiceDir>/<id>.wav`, `AudioAttributes` usage `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`, content `CONTENT_TYPE_SPEECH`), requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` for the whole phrase and abandons it after; a new phrase replaces a playing one; unknown id → skipped (logged, not thrown).
  - `class ClipInstructionObserver(private val player: ControllableClipPlayer, private val currentCue: () -> ManeuverCue?, private val units: () -> Units, private val mode: () -> VoiceMode) : SpokenInstructionObserver` — on trigger, plays `PhraseAssembler.maneuver(currentCue(), instruction.triggerDistanceBeforeManeuver, units())` when mode is ALL; `muteState`/`setMuted`/`stopAndClearQueue` delegate to the player. Alerts (hazards, still there, left area, overspeed) are played by the navigation view model directly, in ALL and ALERTS_ONLY.
  - `tools/make_placeholder_clips.py <clip-ids.txt> <out-dir>`: Python 3 stdlib only (`wave`, `struct`, `math`); for each id writes a 16 kHz mono 16-bit WAV: 120 ms of 880 Hz sine at −12 dBFS with 10 ms fades, then 80 ms silence. The voice plan later adds `assets/voice/<voice-id>/` with the same ids and switches `voiceDir`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun turnLeftIn500Feet() = assertEquals(listOf("turn_left","in_500_feet"), PhraseAssembler.maneuver(ManeuverCue(TURN, LEFT), 150.0, Units.MILES))
@Test fun metric1Km() = assertEquals(listOf("keep_right","in_1_kilometer"), PhraseAssembler.maneuver(ManeuverCue(FORK, RIGHT), 1_050.0, Units.KILOMETERS))
@Test fun noDistanceWhenFarFromClip() = assertEquals(listOf("turn_right"), PhraseAssembler.maneuver(ManeuverCue(TURN, RIGHT), 2_600.0, Units.MILES))
@Test fun nowIsManeuverOnly() = assertEquals(listOf("turn_right"), PhraseAssembler.maneuver(ManeuverCue(TURN, RIGHT), 30.0, Units.MILES))
@Test fun roundaboutThird() = assertEquals(listOf("roundabout_exit_3","in_quarter_mile"), PhraseAssembler.maneuver(ManeuverCue(ROUNDABOUT, null, 3), 400.0, Units.MILES))
@Test fun arriveAtStop() = assertEquals(listOf("arrived_at_stop"), PhraseAssembler.maneuver(ManeuverCue(ARRIVE, null, finalArrival = false), null, Units.MILES))
@Test fun stillThereCrash() = assertEquals(listOf("crash_reported_ahead","still_there"), PhraseAssembler.stillThere(ReportType.CRASH))
@Test fun everyOutputIsAKnownClip() { /* all CueManeuver x CueModifier x exits 1..9 x distances 0..4000 step 25 x both units, plus every alert: output ⊆ ClipIds.ALL */ }
@Test fun clipIdsFileMatches() = assertEquals(File("../voice/clip-ids.txt").readLines().filter { it.isNotBlank() }.toSet(), ClipIds.ALL)
// app, Robolectric
@Test fun everyClipHasAPlaceholder() { ClipIds.ALL.forEach { assertTrue(it, context.assets.list("voice/placeholder")!!.contains("$it.wav")) } }
@Test fun observerHonorsMode() { /* fake player; mode ALL -> one play([turn_left,in_500_feet]); ALERTS_ONLY -> no play; OFF -> no play */ }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.voice.*' :app:testDebugUnitTest --tests 'org.privatenav.app.voice.*'` — Expected: FAIL
- [ ] **Step 3: Implement**, then run `python3 tools/make_placeholder_clips.py voice/clip-ids.txt app/src/main/assets/voice/placeholder`.
- [ ] **Step 4: Run** the Step 2 command — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "voice: clip ids, phrase assembler, clip player, placeholder clips"`

---

### Task 13: Settings, saved places, app graph

**Files:**
- Create: `core/.../settings/Settings.kt` (complete it), `core/.../places/{Place,PlacesStore}.kt`, `app/.../data/{SettingsStore,ServerRepository}.kt`, `app/.../AppGraph.kt`; modify `PrivateNavApp.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/places/PlacesStoreTest.kt`, `core/.../settings/SettingsTest.kt`, `app/src/test/kotlin/org/privatenav/app/data/{SettingsStoreTest,ServerRepositoryTest}.kt`

**Interfaces:**
- Consumes: `Server`, `ServerInfo`, `Discovery`, `ServerRegistry`, `ServerHealth` (Task 3); `HostAllowlist`, `privateNavHttpClient` (Task 4); `RouteOptions`, `Units` (Task 8); `OverspeedMode` (Task 11); `VoiceMode` (Task 12).
- Produces:
  - `enum class ThemeMode { AUTO, DAY, NIGHT }`
  - `@Serializable data class Settings(val onboarded: Boolean = false, val serverAddresses: List<String> = emptyList() /* first = primary */, val voiceMode: VoiceMode = VoiceMode.ALL, val units: Units, val theme: ThemeMode = ThemeMode.AUTO, val shareSpeeds: Boolean = true, val rememberRecents: Boolean = false, val overspeed: OverspeedMode = OverspeedMode.VISUAL_AND_TONE, val routeOptions: RouteOptions = RouteOptions())`; `fun defaultUnits(country: String): Units` (US, LR, MM, GB → MILES; else KILOMETERS).
  - `enum class PlaceKind { HOME, WORK, FAVORITE, RECENT }`; `@Serializable data class Place(val id: String, val name: String, val detail: String?, val at: LatLng, val kind: PlaceKind)`
  - `class PlacesStore(private val file: File) { val places: StateFlow<List<Place>>; suspend fun save(p: Place) /* HOME/WORK replace the previous one */; suspend fun remove(id: String); suspend fun addRecent(p: Place, enabled: Boolean) /* no-op when !enabled; newest first; max 20; dedupe within 30 m */; suspend fun clearRecents() }` — JSON file written atomically (temp file + rename); a corrupt file loads as empty and is replaced on next write.
  - `class SettingsStore(context: Context) { val settings: Flow<Settings>; suspend fun update(transform: (Settings) -> Settings); suspend fun cachedInfo(address: String): ServerInfo?; suspend fun cacheInfo(address: String, info: ServerInfo) }` (DataStore Preferences: settings as one JSON string key; info cache as one key per address). Turning `rememberRecents` off calls `PlacesStore.clearRecents()` (done in `SettingsViewModel`, Task 21).
  - `class ServerRepository(settings: SettingsStore, discovery: Discovery, allowlist: HostAllowlist) { val servers: StateFlow<List<Server>>; val registry: StateFlow<ServerRegistry>; suspend fun refresh() /* re-checks each saved server; keeps cached info when unreachable */; suspend fun add(server: Server, makePrimary: Boolean); suspend fun remove(address: String) }` — the allowlist always equals the union of `hosts` of saved servers (plus nothing else).
  - `class AppGraph(app: Application)` — single owner of: `allowlist`, `http` (Task 4; also `HttpRequestUtil.setOkHttpClient(http)` for MapLibre, from `org.maplibre.android.module.http`), `settingsStore`, `placesStore` (`filesDir/places.json`), `serverRepository`, `serverHealth`, `reportRepository`, `gps`, `navigationEngine` (lazy; endpoint = primary server's `services.routing + "/route"`; `optionsJson = { n -> ValhallaOptions.build(settings.routeOptions, closures.value, settings.units, n).toString() }`), `val closures: MutableStateFlow<List<LatLng>>` (set by Tasks 18 and 19 from `closuresOn`), `clipPlayer`, `segmentTiles`. `PrivateNavApp.graph`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun homeReplacesHome() = runTest { s.save(home("a")); s.save(home("b")); assertEquals(listOf("b"), s.places.value.filter { it.kind == HOME }.map { it.id }) }
@Test fun recentsOffByDefaultNoop() = runTest { s.addRecent(place, enabled = false); assertTrue(s.places.value.isEmpty()) }
@Test fun recentsCappedAndDeduped() = runTest { repeat(25) { s.addRecent(place(it), true) }; assertEquals(20, s.places.value.count { it.kind == RECENT }); s.addRecent(place(24).copy(id = "dup"), true); assertEquals(20, s.places.value.count { it.kind == RECENT }) }
@Test fun persistsAcrossInstances() = runTest { s.save(fav); assertEquals(listOf(fav), PlacesStore(file).also { it.load() }.places.value) }
@Test fun corruptFileIsEmpty() = runTest { file.writeText("{nope"); assertTrue(PlacesStore(file).places.value.isEmpty()) }
@Test fun usMiles() { assertEquals(Units.MILES, defaultUnits("US")); assertEquals(Units.KILOMETERS, defaultUnits("DE")) }
@Test fun settingsDefaults() { val s = Settings(units = Units.MILES); assertTrue(s.shareSpeeds); assertFalse(s.rememberRecents); assertEquals(OverspeedMode.VISUAL_AND_TONE, s.overspeed) }
// app, Robolectric
@Test fun settingsRoundTrip() = runTest { store.update { it.copy(theme = ThemeMode.NIGHT) }; assertEquals(ThemeMode.NIGHT, store.settings.first().theme) }
@Test fun allowlistFollowsServers() = runTest { repo.add(serverA, true); assertTrue(allowlist.allows("a.example")); repo.remove(serverA.address); assertFalse(allowlist.allows("a.example")) }
@Test fun unreachableKeepsCachedInfo() = runTest { /* cached info for A; discovery returns Unreachable -> servers still contains A with cached name */ }
@Test fun backupDisabled() { val ai = context.packageManager.getApplicationInfo(context.packageName, 0); assertEquals(0, ai.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.places.*' --tests 'org.privatenav.core.settings.*' :app:testDebugUnitTest --tests 'org.privatenav.app.data.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "settings, on-device saved places, server repository, app graph"`

---

### Task 14: Day/night: sun times, night map style, theme tokens and font

**Files:**
- Create: `core/.../theme/{SunTimes,NightStyle}.kt`, fixture `core/src/test/resources/style.json` (a trimmed Protomaps light style: background, earth, water, landuse_park, roads_minor, roads_primary, roads_highway, a symbol layer); `app/.../ui/theme/{Color,Type,Theme}.kt`, `app/.../map/MapStyleLoader.kt`, `app/src/main/res/font/atkinson_hyperlegible_next_{regular,semibold,bold,extrabold}.ttf` + `app/src/main/res/raw/ofl_atkinson.txt`
- Test: `core/src/test/kotlin/org/privatenav/core/theme/{SunTimesTest,NightStyleTest}.kt`, `app/src/test/kotlin/org/privatenav/app/ui/theme/ThemeTest.kt`

**Interfaces:**
- Consumes: `LatLng` (Task 2), `ThemeMode` (Task 13).
- Produces:
  - `object SunTimes { fun sunriseSunset(date: LocalDate, at: LatLng, zone: ZoneId): Pair<ZonedDateTime?, ZonedDateTime?>; fun isNight(now: ZonedDateTime, at: LatLng?): Boolean }` — NOAA solar position algorithm (zenith 90.833°); polar day → (null, null) and not night; polar night → (null, null) and night; `at == null` → night between 19:00 and 07:00 local.
  - `fun resolveDark(mode: ThemeMode, now: ZonedDateTime, at: LatLng?): Boolean`
  - `object NightStyle { fun apply(style: JsonObject): JsonObject }` — returns a copy; recolors by layer: `background` and fill layers on source-layer `earth` → `#131B18`; `water` → `#10263A`; `landuse` layers whose id contains `park|wood|grass|forest` → `#17281E`; line layers on `roads` whose id contains `highway` → `#4A3F22`, containing `minor|other|service|link` → `#222D28`, other roads → `#34413B`; casing layers (id contains `casing`) → `#131B18`; symbol `text-color` → `#A9B5AF`, `text-halo-color` → `#131B18`. Unknown layers unchanged. Never adds URLs.
  - `class MapStyleLoader(http: OkHttpClient) { suspend fun load(styleUrl: String, dark: Boolean): BaseStyle }` — fetches the server's style JSON once per URL (memory cache), returns `BaseStyle.Json(text)` with `NightStyle` applied when dark. Glyphs, sprites and PMTiles URLs inside the style stay on the server's hosts (checked by the allowlist anyway).
  - `object PnColors { val Day: PnPalette; val Night: PnPalette }` with every token from design section 3 (surface, surface2, surface3, onSurface, onSurface2, outline, guide, onGuide, report, onReport, route, routeCasing, routeAlt, slow, jam, crash, police, hazard, construction, closed, stalled, danger) as exact hex values; `@Composable fun PrivateNavTheme(dark: Boolean, content: @Composable () -> Unit)` mapping them onto a Material 3 `ColorScheme` (primary = guide) and providing `LocalPnPalette`; `PnType` with drive-xl 48/800, drive-l 28/800, drive-m 20/600, head 28/800, title 22/700, body 16/400, label 14/600, all Atkinson Hyperlegible Next with `fontFeatureSettings = "tnum"`.
  - Font source: official OFL release of Atkinson Hyperlegible Next from `github.com/googlefonts/atkinson-hyperlegible-next` (download at implementation time and commit the four TTFs + OFL). If the download is blocked, stop and report; do not substitute a different font silently.

- [ ] **Step 1: Write the failing tests**

```kotlin
private val atl = LatLng(33.749, -84.388); private val ny = ZoneId.of("America/New_York")
@Test fun atlantaSummer() { val (r, s) = SunTimes.sunriseSunset(LocalDate.of(2026,6,21), atl, ny); assertClose(LocalTime.of(6,27), r!!.toLocalTime(), 5); assertClose(LocalTime.of(20,51), s!!.toLocalTime(), 5) }
@Test fun atlantaWinter() { val (r, s) = SunTimes.sunriseSunset(LocalDate.of(2026,12,21), atl, ny); assertClose(LocalTime.of(7,39), r!!.toLocalTime(), 5); assertClose(LocalTime.of(17,33), s!!.toLocalTime(), 5) }
@Test fun polarNight() { val t = ZonedDateTime.of(2026,12,21,12,0,0,0, ZoneId.of("Europe/Oslo")); assertTrue(SunTimes.isNight(t, LatLng(69.65, 18.96))) }
@Test fun polarDay() { val t = ZonedDateTime.of(2026,6,21,0,30,0,0, ZoneId.of("Europe/Oslo")); assertFalse(SunTimes.isNight(t, LatLng(69.65, 18.96))) }
@Test fun forcedModes() { assertTrue(resolveDark(ThemeMode.NIGHT, noon, atl)); assertFalse(resolveDark(ThemeMode.DAY, midnight, atl)) }
@Test fun nightRecolors() { val out = NightStyle.apply(style); assertEquals("#10263A", out.paint("water", "fill-color")); assertEquals("#4A3F22", out.paint("roads_highway", "line-color")); assertEquals("#A9B5AF", out.paint("places", "text-color")) }
@Test fun nightKeepsSourcesAndUnknownLayers() { val out = NightStyle.apply(style); assertEquals(style["sources"], out["sources"]); assertEquals(style.layer("custom"), out.layer("custom")) }
// app
@Test fun guideColorDay() { compose.setContent { PrivateNavTheme(false) { assertEquals(Color(0xFF0A6B45), MaterialTheme.colorScheme.primary) } } }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.theme.*' :app:testDebugUnitTest --tests 'org.privatenav.app.ui.theme.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "day/night: on-device sun times, night map style, theme tokens, bundled font"`

---

### Task 15: App shell and first run

**Files:**
- Create: `app/.../AppRouter.kt`, `app/.../ui/onboarding/{WelcomeScreen,ChooseServerScreen,AllowLocationScreen,OnboardingViewModel}.kt`, `app/.../ui/components/Banner.kt`, `app/src/main/res/values/strings.xml` (all section 7 copy, server name as `%1$s`); modify `MainActivity.kt`
- Test: `app/src/test/kotlin/org/privatenav/app/ui/onboarding/OnboardingTest.kt`

**Interfaces:**
- Consumes: `AppGraph` (Task 13), `parseCommunityList` (Task 3), `PrivateNavTheme` (Task 14), `LocationPermission` (Task 9).
- Produces:
  - `sealed interface Screen { data object Welcome; data object ChooseServer; data object AllowLocation; data object Map; data object Search; data class Preview(val destination: Place); data object Navigating; data object Settings; data object Servers; data object WhatWeSend }`; `class AppRouter(start: Screen) { val stack: StateFlow<List<Screen>>; fun go(s: Screen); fun back(): Boolean; fun replaceAll(s: Screen) }` (system back pops; `Navigating` back does nothing, End is the only exit).
  - `class OnboardingViewModel(graph: AppGraph) : ViewModel` — `community: List<CommunityEntry>` (from `assets/community.json`), `selected: StateFlow<CommunityEntry?>`, `check: StateFlow<CheckResult?>` for "Use another server", `suspend fun confirm()` → runs `Discovery.check` on the chosen address only, adds it as primary; `fun setShareSpeeds(on: Boolean)`; `fun finish()` → `onboarded = true`, router to `Map`.
  - `MainActivity` hosts `PrivateNavTheme(dark = resolveDark(...))` and renders `router.stack.last()`; start screen = `Map` if `onboarded` else `Welcome`.
  - Copy exactly as design section 7 (Welcome, Choose a server, Location, Location denied later). Primary button text: "Choose a server" disabled until a selection, then "Use <name>".

- [ ] **Step 1: Write the failing tests** (Robolectric Compose; `FakeDiscovery`)

```kotlin
@Test fun welcomeCopy() { show(Screen.Welcome); compose.onNodeWithText("Directions that don't track you").assertIsDisplayed(); compose.onNodeWithText("No account, no phone number, no email.").assertIsDisplayed() }
@Test fun chooseButtonDisabledUntilSelection() { show(Screen.ChooseServer); compose.onNodeWithText("Choose a server").assertIsNotEnabled()
    compose.onNodeWithText("Georgia Community").performClick(); compose.onNodeWithText("Use Georgia Community").assertIsEnabled() }
@Test fun choosingContactsOnlyThatServer() { /* FakeDiscovery records addresses; select + confirm -> recorded == ["https://georgia.privatenav.example"]; nothing contacted before confirm */ }
@Test fun anotherServerErrors() { /* type "bad.example", Check: Unreachable -> "Couldn't reach that address. Check the spelling and try again."; NotPrivateNav -> "That address isn't a Private Nav server."; Found with logs on -> "This server doesn't say its logs are off. You can still add it." */ }
@Test fun speedSwitchDefaultsOn() { show(Screen.AllowLocation); compose.onNodeWithText("Share road speeds").assertIsOn() }
@Test fun notNowFinishesWithoutLocation() { show(Screen.AllowLocation); compose.onNodeWithText("Not now").performClick(); assertEquals(Screen.Map, router.stack.value.last()); assertTrue(settings().onboarded) }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.onboarding.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: shell, router and first-run screens"`

---

### Task 16: Map screen with report and traffic layers

**Files:**
- Create: `app/.../map/{PrivateNavMap,ReportLayer,TrafficLayer,CoverageLayer}.kt`, `app/.../ui/map/{MapScreen,MapViewModel,ReportDetailsSheet}.kt`, `app/.../ui/components/{ServerChip,ReportButton,ReportBadge}.kt`, badge/glyph vector drawables (`ic_badge_crash.xml` … `ic_badge_stalled.xml`: circle crash/police, diamond hazard/construction/stalled, octagon closed)
- Test: `app/src/test/kotlin/org/privatenav/app/ui/map/{MapViewModelTest,MapScreenTest}.kt`

**Interfaces:**
- Consumes: `ReportRepository`, `reportAgeText`, `ReportFlow` (Task 6); `SegmentTileCache`, `trafficLines`, `TrafficLine` (Task 7); `HubClient.vote`, `HubClient.speedsInTile` (Task 5); `ServerRepository`, `ServerHealth` (Tasks 3, 13); `MapStyleLoader` (Task 14); `GpsLocationProvider` (Task 9).
- Produces:
  - `typealias MapSlot = @Composable (Modifier) -> Unit` — every screen with a map takes one; production passes `PrivateNavMap`, tests pass `{ Box(it) }` (MapLibre's native renderer cannot run under Robolectric).
  - `@Composable fun PrivateNavMap(style: BaseStyle?, uiState: NavigationUiState?, mapState: NavigationMapState, reports: List<Report>, traffic: List<TrafficLine>, outside: Coverage?, route: Polyline?, alternatives: List<Polyline>, onReportTap: (Report) -> Unit, modifier: Modifier)` — wraps Ferrostar `NavigationMapView` (route line, puck, camera); adds maplibre-compose layers: `ReportLayer` (GeoJSON point source; `SymbolLayer` with the badge images, 30 dp badge, 48 dp hit area via `onClick` on the layer and a radius query), `TrafficLayer` (line source; slow solid `#B87200`/`#F0A92A`, jam dashed `#D23B2E`/`#FF7866`), `CoverageLayer` (hatch at 8–10 % opacity outside the coverage polygon, dashed edge); attribution text "© OpenStreetMap contributors" always visible. Ornaments: compass and scale bar off.
  - `class MapViewModel(graph: AppGraph) : ViewModel` exposing `state: StateFlow<MapUiState>`, where `data class MapUiState(val serverName: String?, val reachable: Boolean, val hasLocation: Boolean, val gpsOn: Boolean, val reports: List<Report>, val traffic: List<TrafficLine>, val selected: Report?, val ownIds: Set<String>, val insideCoverage: Boolean, val tripEnded: Boolean, val toast: String?)`; `fun onViewport(b: BBox)` (debounced 1 s; refreshes reports for the viewport and, when the server has `segments` + `map_data`, traffic for viewport tiles ≤ 16), `fun select(r: Report?)`, `fun vote(stillThere: Boolean)` (then "Thanks. Marked gone." / "Thanks. Marked still there." for 3 s; `NOT_FOUND` → closes the sheet silently), `fun retry()` (server refresh), `fun resumeTrip()`.
  - `@Composable fun MapScreen(vm: MapViewModel, map: MapSlot, onSearch: () -> Unit, onSettings: () -> Unit, onWhatWeSend: () -> Unit, onReport: () -> Unit)` — layout per design: search pill "Where to?" with settings button inside, server chip (shield + name, TalkBack "Connected to <name>. See what we send."), Report 72 dp bottom-left (hidden outside coverage), Locate bottom-right, OSM credit; banners: unreachable ("Can't reach <name>" + [Try again]), location off ("Location is off. Turn it on to see where you are and get directions." + [Open settings]); report details sheet: badge, type, age text, "From drivers." or "From <feed>"/"From official sources" for official (the hub does not send feed names: use "From official sources."), "Still there?" [Gone] [Yes] only for user reports.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun serverChipNamesServer() { compose.onNodeWithContentDescription("Connected to Georgia Community. See what we send.").assertIsDisplayed() }
@Test fun unreachableBanner() { state = state.copy(reachable = false); compose.onNodeWithText("Can't reach Georgia Community").assertIsDisplayed(); compose.onNodeWithText("Try again").assertHasClickAction() }
@Test fun noLocationShowsLocationOffBanner() { state = state.copy(hasLocation = false); compose.onNodeWithText("Location is off. Turn it on to see where you are and get directions.").assertIsDisplayed() }
@Test fun reportHiddenOutsideCoverage() { state = state.copy(insideCoverage = false); compose.onNodeWithContentDescription("Report something on the road").assertDoesNotExist() }
@Test fun officialHasNoVoteButtons() { state = state.copy(selected = officialClosure); compose.onNodeWithText("Gone").assertDoesNotExist(); compose.onNodeWithText("From official sources.").assertIsDisplayed() }
@Test fun voteGoneSendsOnceAndThanks() = runTest { vm.select(userCrash); vm.vote(false); assertEquals(listOf("/v1/reports/${userCrash.id}/vote"), hubPaths()); assertEquals("Thanks. Marked gone.", vm.state.value.toast) }
@Test fun viewportRefreshUsesTilesOnly() = runTest { vm.onViewport(smallBox); advanceTimeBy(1_100); assertTrue(hubPaths().all { it.startsWith("/v1/reports?tile=12/") || it.startsWith("/v1/speeds?tile=12/") }) }
@Test fun zoomedOutFetchesNothing() = runTest { vm.onViewport(hugeBox); advanceTimeBy(1_100); assertTrue(hubPaths().isEmpty()) }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.map.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same plus `./gradlew :app:assembleDebug` — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: map screen with report, traffic and coverage layers"`

---

### Task 17: Search and saved places UI

**Files:**
- Create: `core/.../search/PhotonClient.kt`, fixture `core/src/test/resources/photon.json`; `app/.../ui/search/{SearchScreen,SearchViewModel}.kt`
- Test: `core/src/test/kotlin/org/privatenav/core/search/PhotonClientTest.kt`, `app/src/test/kotlin/org/privatenav/app/ui/search/SearchScreenTest.kt`

**Interfaces:**
- Consumes: `PlacesStore`, `Place` (Task 13); `Coverage` (Task 2); `ServerRepository` (Task 13).
- Produces:
  - `data class SearchResult(val name: String, val detail: String?, val at: LatLng)`; `class PhotonClient(private val http: OkHttpClient, private val searchBase: String) { suspend fun search(query: String): List<SearchResult> }` — GET `<searchBase>/api?q=<query>&limit=10&lang=en` and nothing else (no `lat`/`lon`/`bbox`); GeoJSON features: name = `properties.name` (else `street` + `housenumber`), detail = joined `city`, `state`; blank query → empty without a request.
  - `class SearchViewModel(graph: AppGraph) : ViewModel` — `query`, `results: StateFlow<SearchUi>` where `sealed interface SearchUi { data object Empty; data object Loading; data class Results(val items: List<ResultRow>); data class NoResults(val query: String); data object Offline }`, `data class ResultRow(val result: SearchResult, val distanceText: String?, val outside: Boolean)`; debounce 300 ms; saved places (Home, Work, favorites) and, when enabled, recents shown in `Empty`; `fun pick(row)` adds a recent (if enabled) and routes to `Preview`; `fun save(row, kind)`.
  - Screen copy: empty "Search for an address or place. Nothing you search is saved."; note "Searches go to <name> and nowhere else. Nothing you search is saved."; no results 'No places match "<q>". Check the spelling, or try a nearby street or town.'; outside rows "Outside <name>'s area" with the coverage icon. Long-press / overflow on a result: "Save as Home", "Save as Work", "Save to favorites".

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun sendsOnlyTheWords() = runTest { server.enqueue(ok(res("photon.json"))); client.search("piedmont park")
    val u = server.takeRequest().url; assertEquals("/api", u.encodedPath); assertEquals(setOf("q","limit","lang"), u.queryParameterNames); assertEquals("piedmont park", u.queryParameter("q")) }
@Test fun parsesFeatures() = runTest { server.enqueue(ok(res("photon.json"))); val r = client.search("x").first(); assertEquals("Piedmont Park", r.name); assertEquals("Atlanta, Georgia", r.detail) }
@Test fun blankQueryNoRequest() = runTest { assertTrue(client.search("  ").isEmpty()); assertEquals(0, server.requestCount) }
// app
@Test fun outsideResultMarked() { /* result outside coverage -> "Outside Georgia Community's area" shown */ }
@Test fun noResultsCopy() { compose.onNodeWithText("No places match \"zzzz\". Check the spelling, or try a nearby street or town.").assertIsDisplayed() }
@Test fun recentsNotStoredWhenOff() = runTest { vm.pick(row); assertTrue(places.places.value.none { it.kind == PlaceKind.RECENT }) }
@Test fun homeShownWhenEmpty() { /* saved Home -> "Home" row visible in Empty state */ }
```

- [ ] **Step 2: Run** `./gradlew :core:test --tests 'org.privatenav.core.search.*' :app:testDebugUnitTest --tests 'org.privatenav.app.ui.search.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "search via the server's geocoder, saved places on the phone"`

---

### Task 18: Route preview: alternatives, avoid options, multi-stop, coverage

**Files:**
- Create: `app/.../ui/preview/{RoutePreviewScreen,RoutePreviewViewModel,RouteOptionsSheet}.kt`, `app/.../ui/components/RouteCard.kt`
- Test: `app/src/test/kotlin/org/privatenav/app/ui/preview/RoutePreviewTest.kt`

**Interfaces:**
- Consumes: `NavigationEngine.routes`, `RouteSummary` (Task 9); `ValhallaOptions`, `closuresOn`, `reportsOn` (Task 8); `ReportRepository.refreshForRoute` (Task 6); `Coverage.fractionOutside` (Task 2); `SettingsStore` (Task 13).
- Produces:
  - `interface RouteSource { suspend fun routes(from: LatLng, stops: List<LatLng>): List<RouteSummary> }` (production wraps `NavigationEngine`; tests fake it — Ferrostar cannot run in JVM tests).
  - `class RoutePreviewViewModel(graph: AppGraph, routeSource: RouteSource) : ViewModel` — `state: StateFlow<PreviewUi>`: `data class PreviewUi(val stops: List<Place>, val loading: Boolean, val cards: List<RouteCardUi>, val selected: Int, val outside: Boolean, val error: PreviewError?, val options: RouteOptions)`; `data class RouteCardUi(val minutes: Int, val tag: String /* "Fastest" or "+3 min" */, val distanceText: String, val via: String?, val chips: List<String> /* "1 crash reported", "Road closed" */, val summary: RouteSummary)`; `enum class PreviewError { SERVER_DIDNT_ANSWER, NO_ROUTE, NO_LOCATION }`.
  - Routing sequence: request routes → `refreshForRoute` for each returned line → if `closuresOn` is non-empty for the fastest, set `graph.closures` to them and request once more (the options supplier reads `graph.closures`), then show the second result. Up to 3 cards; cards sorted by duration.
  - `fun addStop(p: Place)`, `fun moveStop(from: Int, to: Int)` (up/down buttons, not drag-only), `fun removeStop(i: Int)`, max `ValhallaOptions.MAX_STOPS`; `fun setOptions(o: RouteOptions)` (persists to settings and re-routes); `fun go()` → `NavigationEngine.start(selected)` and router to `Navigating`.
  - Copy: outside banner "**Part of this trip is outside <name>'s area** / Directions keep working there. Reports, traffic and rerouting stop at the edge. / Add another server"; errors "Couldn't find a route. <name> didn't answer. [Try again]" / "No route found to this place by car."; Go button 72 dp. Options sheet: three switches "Avoid tolls", "Avoid highways", "Avoid ferries".

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun cardsTaggedAndSorted() = runTest { fake.routes = listOf(r(900.0), r(720.0)); vm.load(); with(vm.state.value) { assertEquals(listOf(12, 15), cards.map { it.minutes }); assertEquals("Fastest", cards[0].tag); assertEquals("+3 min", cards[1].tag) } }
@Test fun closureTriggersSecondRequest() = runTest { /* first route passes a CLOSED report -> fake receives 2 calls; second call's options contain exclude_polygons */ }
@Test fun reportChips() = runTest { /* 1 crash near fastest -> chip "1 crash reported"; other route -> "No reports." */ }
@Test fun outsideBanner() = runTest { /* route 30 % outside -> outside true; banner title "Part of this trip is outside Georgia Community's area" */ }
@Test fun serverErrorCopy() = runTest { fake.fail = HubException(UNREACHABLE); vm.load(); compose.onNodeWithText("Couldn't find a route. Georgia Community didn't answer.").assertIsDisplayed() }
@Test fun stopsCappedAtFive() = runTest { repeat(7) { vm.addStop(place(it)) }; assertEquals(5, vm.state.value.stops.size) }
@Test fun moveStop() = runTest { /* A,B,C; moveStop(2,0) -> C,A,B and re-route called with that order */ }
@Test fun avoidTollsPersistsAndReroutes() = runTest { vm.setOptions(RouteOptions(avoidTolls = true)); assertTrue(settings().routeOptions.avoidTolls); assertEquals(2, fake.calls) }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.preview.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: route preview with alternatives, avoid options and stops"`

---

### Task 19: Navigation screen and trip orchestration

**Files:**
- Create: `app/.../ui/nav/{NavigationScreen,NavigationViewModel,TurnSign,LaneRow,SpeedCluster,TripBar}.kt`, `app/.../ui/components/PromptCard.kt`
- Test: `app/src/test/kotlin/org/privatenav/app/ui/nav/{NavigationViewModelTest,NavigationScreenTest}.kt`

**Interfaces:**
- Consumes: `DriveState`, `NavigationEngine` (Task 9); `CoverageTracker`, `StillThere`, `PromptArbiter`, `FasterRoute`, `RecheckPolicy` (Task 10); `OverspeedMonitor`, `displaySpeed` (Task 11); `PhraseAssembler`, `ControllableClipPlayer`, `VoiceMode` (Task 12); `SpeedUploadQueue`, `SpeedSampler`, `SegmentMatcher`, `Odometer`, `SegmentTileCache` (Task 7); `ReportRepository` (Task 6); `HubClient` (Task 5); `RouteSource` (Task 18).
- Produces:
  - `interface DriveSource { val drive: StateFlow<DriveState>; val fixes: Flow<Fix>; fun replace(route: RouteSummary); fun stop() }` (production adapts `NavigationEngine` + `GpsLocationProvider`; tests drive it by hand).
  - `class NavigationViewModel(graph: AppGraph, drive: DriveSource, routes: RouteSource, nowMs: () -> Long) : ViewModel` — `state: StateFlow<NavUi>`: `data class NavUi(val drive: DriveState, val prompt: Prompt?, val promptSecondsLeft: Int?, val pill: Pill?, val overspeed: Boolean, val units: Units, val muted: Boolean, val reportVisible: Boolean, val arrived: Boolean, val toast: String?)`, `enum class Pill { OUTSIDE_AREA, BACK_IN_AREA /* 4 s */, UNREACHABLE, OFF_ROUTE_OUTSIDE, REROUTING }`.
    Server in use: routing stays on the server that computed the route (the primary); hub calls (reports, votes, speeds, segment tiles) go to `registry.serverFor(position)`; "inside" means some saved server covers the position (a user-added second server is used only inside its own area). After each report refresh, `graph.closures = closuresOn(remaining route, reports)` so Ferrostar reroutes avoid them.
    On every fix: odometer, segment match (segment tiles for tiles around the fix, only when the server has `segments` + `map_data.version`), sampler → upload queue (`canSend` = shareSpeeds && inside && navigating), coverage tracker (LEFT → `Prompt.LeftArea` + `PhraseAssembler.leftArea()`; RETURNED → pill `BACK_IN_AREA` + `backInArea()`), still-there candidate → `Prompt.StillThere` + `stillThere(type)`, overspeed → visual flag and `overspeed()` clip when `playTone`, arbiter `tick`.
    Every 180 s inside coverage while reachable: `refreshForRoute(remaining route)`; if `RecheckPolicy.shouldRecheck(...)` → `routes(current position, remaining stops)` → `FasterRoute.evaluate` → `Prompt.FasterRoute` (voice `faster_route_found`).
    Answers: `answerStillThere(stillThere: Boolean)` → `HubClient.vote` (toast "Thanks. Marked still there." / "Thanks. Marked gone.", 3 s); `switchRoute()` → `drive.replace` + toast "Switched to faster route"; `keepRoute()`; `dismissLeftArea()`.
    Off route: inside → pill `REROUTING` ("Rerouting…", Ferrostar reroutes) + `rerouting()` clip; outside → pill `OFF_ROUTE_OUTSIDE` ("You're off route. Rerouting isn't available here. Head back to the blue line.").
    `end()` → `drive.stop()`, `queue.tripEnded()`, router to Map with "Trip ended" [Resume] for 8 s (`resume()` restarts with the same remaining stops). Arrival → `Arrived` card ("You've arrived" / "Private Nav keeps no record of this trip." [Done]), `queue.tripEnded()`; nothing about the trip is persisted anywhere.
  - Composables: `TurnSign(drive, units)` — green guide card, 72 dp arrow, distance in drive-xl (never truncated), maneuver 24 sp bold, street one line with ellipsis, `LaneRow` under it when lanes exist (active lanes filled white); merged semantics "Next turn: in 500 feet, turn right onto Ponce de Leon Ave"; drawn above every sheet and scrim. `SpeedCluster(speed, limit, units, over)` — 80 dp disc with current speed, Ferrostar `USStyleSpeedLimitView` for MILES or `ViennaConventionStyleSpeedLimitView` for KILOMETERS next to it only when limit exists, disc turns `danger` color when `over`; semantics "Your speed 34 miles per hour. Speed limit 35." `TripBar` — End (64 dp, "End trip"), time left + "6.2 mi, arrive 9:55", overview ("Show whole route"). `PromptCard` — badge, subject, question, two equal half-width × 72 dp buttons (Gone left / Yes right; Keep left / Switch right), draining 10 s bar (hidden with reduced motion), `liveRegion = Assertive`, role alert dialog semantics.
  - Keep screen on while navigating (`KeepScreenOnDisposableEffect` from Ferrostar).

- [ ] **Step 1: Write the failing tests** (fake `DriveSource`, fake `RouteSource`, MockWebServer hub, virtual time)

```kotlin
@Test fun leavingAreaPromptsAndSpeaks() = runTest { feedFixes(outside, 3); assertEquals(PromptKind.LEFT_AREA, vm.state.value.prompt!!.kind); assertEquals(listOf("left_area"), player.played.last()) }
@Test fun outsideHidesReportAndStopsSpeeds() = runTest { feedFixes(outside, 3); vm.dismissLeftArea(); assertFalse(vm.state.value.reportVisible); assertEquals(Pill.OUTSIDE_AREA, vm.state.value.pill); /* completed segment outside -> 0 speed requests after 10 min */ }
@Test fun stillThereAskedOncePerReport() = runTest { /* report 400 m ahead -> prompt; answer Yes -> one vote request {"still_there":true}; later fixes -> no second prompt for it */ }
@Test fun stillThereTimeoutSendsNothing() = runTest { /* prompt shown; advance 10_001 -> prompt null, 0 vote requests */ }
@Test fun fasterRouteOfferedNotSwitched() = runTest { /* new closure on route, recheck returns route 5 min faster -> prompt FasterRoute(savesMin=5, CLOSURE); drive.replaced is empty until switchRoute() */ }
@Test fun noRecheckWithoutChange() = runTest { advanceTimeBy(600_000); assertEquals(0, routes.calls) }
@Test fun overspeedToneOnce() = runTest { /* limit 56.3, speed 75 for 5 s -> overspeed true, overspeed_tone played once */ }
@Test fun alertsOnlyModeSkipsManeuversKeepsAlerts() = runTest { /* VoiceMode.ALERTS_ONLY: left_area still played */ }
@Test fun endDropsPendingSpeeds() = runTest { /* queued item, end() -> pendingCount 0 */ }
@Test fun arrivedCopy() { state = arrived; compose.onNodeWithText("Private Nav keeps no record of this trip.").assertIsDisplayed() }
@Test fun turnSignSemantics() { compose.onNodeWithContentDescription("Next turn: in 500 feet, turn right onto Ponce de Leon Ave").assertIsDisplayed() }
@Test fun speedSemantics() { compose.onNodeWithContentDescription("Your speed 34 miles per hour. Speed limit 35.").assertIsDisplayed() }
@Test fun laneRowShowsActive() { /* lanes [left, straight(active), right] -> 3 lane nodes, one with stateDescription "Use this lane"; parent semantics "Use the middle lane" */ }
@Test fun promptButtonsEqualSize() { /* Gone and Yes width equal ±1 dp, height >= 72 dp */ }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.nav.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: navigation screen, prompts, coverage, speeds and voice wiring"`

---

### Task 20: Report flow UI (map and driving)

**Files:**
- Create: `app/.../ui/report/ReportSheet.kt`; modify `MapScreen.kt`, `NavigationScreen.kt`, `MapViewModel.kt`, `NavigationViewModel.kt` (both own a `ReportFlow`)
- Test: `app/src/test/kotlin/org/privatenav/app/ui/report/ReportSheetTest.kt`

**Interfaces:**
- Consumes: `ReportFlow`, `ReportFlowState` (Task 6); `ReportRepository.addOwn` (Task 6); `HubClient.submitReport` (Task 5); `ClipPlayer` (`report_sent_tone`, Task 12).
- Produces:
  - `@Composable fun ReportSheet(state: ReportFlowState, onChoose: (ReportType) -> Unit, onCancel: () -> Unit, onUndo: () -> Unit, driving: Boolean)` — title "Report", subtitle "At the spot where you opened this", six tiles 2×3 (~150 × 112 dp) in order Crash, Police, Hazard, Road closed, Construction, Stalled car, each with shape badge + label, TalkBack "Report crash" etc.; [Cancel] 64 dp; the sheet's scrim never covers the turn sign. In the prompt spot: `Pending` → "Crash reported" + [Undo] (64 dp) for the 5 s window with `report_sent_tone` played on choose; `Canceled` → "Report canceled"; `Failed` → "Couldn't send report. Check your connection."; the Report button is hidden while a card shows.
  - The `ReportFlow` lives in the view model (survives configuration changes). Its `send` is `hub.submitReport`; `onSent` → `reportRepository.addOwn`.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun sixTilesInOrder() { open(); assertEquals(listOf("Report crash","Report police","Report hazard","Report road closed","Report construction","Report stalled car"),
    compose.onAllNodes(hasClickAction() and hasContentDescriptionStartingWith("Report ")).fetchSemanticsNodes().map { it.contentDescription() }) }
@Test fun undoWithinFiveSecondsSendsNothing() = runTest { open(); tap("Report crash"); advanceTimeBy(3_000); compose.onNodeWithText("Undo").performClick(); advanceTimeBy(10_000); assertEquals(0, hubReportPosts()); compose.onNodeWithText("Report canceled").assertExists() }
@Test fun sendsAfterUndoWindowAndShowsOwnBadge() = runTest { open(); tap("Report police"); advanceTimeBy(5_100); assertEquals(1, hubReportPosts()); assertTrue(repo.reports.value.any { it.type == ReportType.POLICE }) }
@Test fun pendingReportSurvivesRecreate() = runTest { /* ActivityScenario: open, tap crash, recreate() at 2 s, advance to 6 s -> exactly 1 POST */ }
@Test fun sheetClosesAfter10s() = runTest { open(); advanceTimeBy(10_100); compose.onNodeWithText("At the spot where you opened this").assertDoesNotExist(); assertEquals(0, hubReportPosts()) }
@Test fun drivingTargetSizes() { open(driving = true); compose.onNodeWithText("Cancel").assertHeightIsAtLeast(64.dp) }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.report.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: one-tap report sheet with 5 s undo"`

---

### Task 21: Settings, Servers and What We Send

**Files:**
- Create: `app/.../ui/settings/{SettingsScreen,ServersScreen,WhatWeSendScreen,SettingsViewModel}.kt`
- Test: `app/src/test/kotlin/org/privatenav/app/ui/settings/SettingsTest.kt`

**Interfaces:**
- Consumes: `SettingsStore`, `PlacesStore`, `ServerRepository` (Task 13); `Discovery`, `parseCommunityList` (Task 3); `Units`, `VoiceMode`, `ThemeMode`, `OverspeedMode`.
- Produces:
  - `class SettingsViewModel(graph: AppGraph) : ViewModel` — exposes `Settings`, `fun set(transform: (Settings) -> Settings)`; turning `rememberRecents` off also calls `placesStore.clearRecents()`; servers: `check(address)`, `add(server)`, `remove(address)`, `makePrimary(address)`.
  - Settings rows and copy exactly per design section 7 "Settings", plus **Speed alert** (Off / On screen / On screen and sound, maps to `OverspeedMode`) under Driving, and **Route options** (Avoid tolls / Avoid highways / Avoid ferries) under Driving. Voice row lists "Placeholder tones" until the voice plan adds voices. About: "Map data: © OpenStreetMap contributors", "Source code: GPL-3.0" (shows the URL from `BuildConfig.SOURCE_URL` = the project's repo; no tap-out to a browser is required, a long-press copies it).
  - Servers screen per design ("Your servers", explanatory line, Add by address with [Check] → found card with name, area (from `map_data.state` or "Covers the area shown on the map"), "Logs off." / logs-on warning, [Add this server]; community list with [Add] / "Added"; footer "This list comes with the app. Adding a server contacts only that server.").
  - What We Send: the full text in design section 7, with "<name>" and "<address host>" of the primary server, units-aware rows ("about 30 feet"/"about 10 meters"; "the first or last third of a mile"/"the first or last 500 meters"), the "While you drive" row says "You can turn this off." and shows the current switch state.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun whatWeSendNamesServerAndHost() { compose.onNodeWithText("Everything goes to one place: Georgia Community (georgia.privatenav.example). Nothing goes to anyone else.", substring = true).assertExists() }
@Test fun whatWeSendMetric() { units = KILOMETERS; compose.onNodeWithText("rounded to about 10 meters", substring = true).assertExists(); compose.onNodeWithText("first or last 500 meters", substring = true).assertExists() }
@Test fun neverSentBox() { compose.onNodeWithText("Anything to advertisers, analytics or Google.").assertExists() }
@Test fun recentsOffClearsThem() = runTest { places.addRecent(p, true); vm.set { it.copy(rememberRecents = true) }; vm.set { it.copy(rememberRecents = false) }; assertTrue(places.places.value.none { it.kind == PlaceKind.RECENT }) }
@Test fun shareSpeedsSwitch() = runTest { compose.onNodeWithText("Share road speeds").performClick(); assertFalse(settings().shareSpeeds) }
@Test fun communityAddShowsAdded() = runTest { /* tap Add on Georgia Community -> Discovery called with its address only -> row shows "Added" */ }
@Test fun speedAlertOptions() { compose.onNodeWithText("On screen and sound").assertIsSelected() }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.ui.settings.*'` — Expected: FAIL
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** same — Expected: PASS
- [ ] **Step 5: Commit** `git commit -m "app: settings, servers and what-we-send screens"`

---

### Task 22: Accessibility verification across screens

**Files:**
- Create: `app/src/test/kotlin/org/privatenav/app/a11y/{TargetSizeTest,LabelsTest,FontScaleTest,ReducedMotionTest}.kt`, `app/.../ui/components/A11y.kt` (shared modifiers); modify screens where tests fail.
- Test: those files

**Interfaces:**
- Consumes: every screen composable with fake state (Tasks 15–21).
- Produces:
  - `fun Modifier.driveTarget(): Modifier` (min 64 dp) and `fun Modifier.anyTarget(): Modifier` (min 48 dp); `val LocalReducedMotion: ProvidableCompositionLocal<Boolean>` read from `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`; `@Composable fun cappedFontScale(max: Float = 1.3f)` wrapper used by the driving screen.
  - Haptic turn cue: a short `HapticFeedbackType.LongPress`-equivalent vibration via `View.performHapticFeedback` when a maneuver phrase plays (no `VIBRATE` permission needed).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun everyClickableAtLeast48dp() { allScreens.forEach { s -> show(s); compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { assertTrue("$s ${it.config}", it.size.width >= 48.dp.px && it.size.height >= 48.dp.px) } } }
@Test fun drivingClickablesAtLeast64dp() { show(navigating); compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { assertTrue(it.size.height >= 64.dp.px) }
    compose.onNodeWithContentDescription("Report something on the road").assertWidthIsAtLeast(88.dp) }
@Test fun everyClickableHasAName() { allScreens.forEach { show(it); compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach { n -> assertTrue(n.config.contains(SemanticsProperties.ContentDescription) || n.config.contains(SemanticsProperties.Text)) } } }
@Test fun designLabels() { show(navigating); listOf("End trip", "Show whole route", "Voice guidance on. Tap to mute.", "Report something on the road").forEach { compose.onNodeWithContentDescription(it).assertExists() } }
@Test fun planningScalesTo200() { withFontScale(2.0f) { show(settings); compose.onNodeWithText("What we send").assertIsDisplayed() } }
@Test fun drivingCappedAt130() { withFontScale(2.0f) { show(navigating); /* distance text font size == 48 sp * 1.3 */ } }
@Test fun streetEllipsizedDistanceNot() { /* 80-char street name -> street node has 1 line; distance text fully shown */ }
@Test fun reducedMotionHidesTimerBar() { withReducedMotion { show(prompt); compose.onNodeWithTag("prompt-timer").assertDoesNotExist() } }
```

- [ ] **Step 2: Run** `./gradlew :app:testDebugUnitTest --tests 'org.privatenav.app.a11y.*'` — Expected: FAIL for any screen not meeting the rules
- [ ] **Step 3: Fix** the screens until the rules hold; add the haptic cue in `ClipInstructionObserver`'s caller.
- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest` — Expected: PASS (whole app suite)
- [ ] **Step 5: Commit** `git commit -m "app: accessibility checks across all screens"`

---

### Task 23: Signed release build, R8, key handling, README

**Files:**
- Create: `android/tools/make-release-key.sh`, `android/README.md`, `android/app/proguard-rules.pro`; modify `android/app/build.gradle.kts`
- Test: release build + `tools/check-apk.sh` + `apksigner verify` (commands below)

**Interfaces:**
- Consumes: the whole app.
- Produces:
  - Signing: `signingConfigs.release` reads, in order, `android/keystore.properties` (gitignored; keys `storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or env vars `PN_KEYSTORE`, `PN_KEYSTORE_PASSWORD`, `PN_KEY_ALIAS`, `PN_KEY_PASSWORD`. With neither present, `assembleRelease` still builds but produces unsigned APKs and prints one warning line (CI case).
  - `buildTypes.release`: `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-android-optimize.txt` + `proguard-rules.pro` (keep `com.sun.jna.**` and `uniffi.ferrostar.**` (Ferrostar ships these as consumer rules marked "needs validation"; repeat them here), keep `kotlinx.serialization` `@Serializable` classes in `org.privatenav.**`, keep `org.maplibre.android.**` native-called classes as MapLibre's consumer rules require).
  - `splits.abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = true }`; `versionCode` from `CoreVersion` (`major*10000+minor*100+patch`) times 10 plus ABI digit.
  - `tools/make-release-key.sh <dir outside repo>`: refuses to write inside the git work tree; runs `keytool -genkeypair -keystore <dir>/privatenav-release.jks -alias privatenav -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Private Nav"` prompting for passwords (no passwords on the command line); prints the `keystore.properties` lines to paste.
  - `android/README.md`: prerequisites (JDK 21, `ANDROID_HOME`, the Maven mirror property), build/test commands, release key handling (generate once with the script, store the `.jks` and passwords in a password manager plus an offline backup, never commit, losing it means users must uninstall to update, F-Droid signs its own builds unless reproducible builds are set up later), the privacy guards (`verifyNoTrackers`, `check-apk.sh`, allowlist), and **Device checks** that cannot run here (no KVM): first launch with no Play Services (de-Googled phone or emulator image without Google APIs), real Valhalla route + navigation on the Georgia server, voice ducking over music, TalkBack order on the driving screen (turn sign → prompt → trip bar → Report), sunlight/night legibility, font scaling, R8 release build runtime (JNA/uniffi keep rules), network capture showing only the server's hosts (e.g. PCAPdroid in no-root mode, which is itself on F-Droid).

- [ ] **Step 1: Generate a throwaway key outside the repo and build**

Run:
```bash
cd android
tools/make-release-key.sh /tmp/pn-key   # answer prompts; then write android/keystore.properties pointing at it
./gradlew clean check assembleRelease
```
Expected: BUILD SUCCESSFUL; `app/build/outputs/apk/release/` contains `app-arm64-v8a-release.apk`, `app-armeabi-v7a-release.apk`, `app-x86_64-release.apk`, `app-universal-release.apk`.

- [ ] **Step 2: Verify signature, permissions and no Vulkan requirement**

Run:
```bash
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-arm64-v8a-release.apk
tools/check-apk.sh app/build/outputs/apk/release/app-universal-release.apk
git status --porcelain | grep -E 'jks|keystore' && echo LEAK || echo clean
```
Expected: `Signer #1 certificate DN: CN=Private Nav`; check-apk `OK`; `clean`.

- [ ] **Step 3: Verify the unsigned path** — move `keystore.properties` away, run `./gradlew assembleRelease`; Expected: BUILD SUCCESSFUL with the one warning line and `*-release-unsigned.apk` outputs. Restore it.

- [ ] **Step 4: Commit**

```bash
git add android/app/build.gradle.kts android/app/proguard-rules.pro android/tools/make-release-key.sh android/README.md
git commit -m "android: signed release build, R8 rules, key handling docs"
```

---

## Toolchain spike record (2026-12-14, throwaway, not committed)

A minimal Compose app depending on Ferrostar `core`, `ui-compose`, `ui-maplibre` 0.61.0 and maplibre-compose 0.13.0 was built in this container with the versions in Global Constraints:
- `./gradlew assembleDebug` → 85 MB debug APK (all ABIs). `./gradlew assembleRelease` with R8, resource shrinking, ABI splits and a locally generated key → arm64 18 MB, armv7 14 MB, x86_64 18 MB, universal 63 MB; `apksigner verify` OK.
- Robolectric 4.18.1 + Compose UI test + MockWebServer tests pass (`testDebugUnitTest`). A Kotlin/JVM `:core` module next to the AGP 9 app module builds and tests.
- `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`: 181 modules, none from `com.google.android.gms`, Firebase, Play Core, or any analytics/crash/telemetry vendor (Google-published libraries present are AndroidX, `com.google.code.gson:gson`, `com.google.guava:listenablefuture`, all plain libraries). DEX strings contain no `com/google/android/gms`. Ferrostar's Play Services support is a separate artifact (`google-play-services`) we never add.
- Merged manifest permissions: INTERNET, FINE/COARSE location (Ferrostar), ACCESS_NETWORK_STATE (MapLibre), ACCESS_WIFI_STATE (MapLibre; removed with `tools:node="remove"`), and AndroidX's internal `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
- MapLibre native library contains the PMTiles reader (`pmtiles://` sources from the server bundle work without a z/x/y endpoint).
- Pitfalls hit: core library desugaring required by Ferrostar; MapLibre 13 default artifact requires Vulkan (use `android-sdk-opengl`); `jvmToolchain(17)` fails with only JDK 21; Maven Central answers 429 to this container (use the mirror property); Ferrostar's native core cannot load in JVM tests; the SDK's `sdkmanager` is deprecated in favor of `android sdk` but still works; `platforms;android-37.0` is the package name for API 37.
