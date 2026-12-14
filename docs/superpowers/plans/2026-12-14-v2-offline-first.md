# Private Nav v2 "offline-first" Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Maps, routing and search run on the phone from a signed, downloaded state map pack (Georgia first). An automated pipeline builds the pack. The server is optional and tiny: a hub for reports and speeds.

**Architecture:** The app gets a `pack` layer in `android/core` (formats, Ed25519 verification, resumable download, atomic install, SQLite readers, traffic file writer). A per-job chooser picks local or server. Valhalla runs on the phone through valhalla-mobile behind Ferrostar's `CustomRouteProvider`. The Python pipeline in the bundle builder reuses the routing, segment and places code, adds search and data SQLite builders, and runs in GitHub Actions to draft releases. The hub learns stable segment keys and can run without Valhalla.

**Tech Stack:**
- Kotlin 2.5, AGP 9.5.3, Ferrostar 0.61, MapLibre 13.8
- `io.github.rallista:valhalla-mobile:0.6.6`
- `androidx.sqlite` bundled driver
- BouncyCastle `bcprov-jdk18on`
- WorkManager
- Python 3.12+ with pyvalhalla 3.9.3, osmium 4.4.0, shapely, pmtiles
- Rust (axum) with `ed25519-dalek`
- GitHub Actions

**Spec:** `docs/superpowers/specs/2026-12-14-v2-offline-first-design.md` (section numbers below, written "§", refer to it).

## Global Constraints

- **Gradle** (from `android/`): `./gradlew --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process <tasks>`. Written below as `$G`.
- **Python tests** (from `bundle/tests/`): `.venv/bin/python -m pytest -q <files>`. Written below as `$PY`. In a fresh worktree, create the venv first: `python3 -m venv .venv && .venv/bin/pip install -r requirements.txt`.
- **Hub tests:** `cargo test --manifest-path hub/Cargo.toml`. Written below as `$CARGO`.
- **Commits:** every commit message ends with:
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01FQN8SEAEMfxBNeoSkdVkCT
  ```
  No model IDs in repo files. No force-push. Commit by path.
- **No new network peer** other than saved servers/hubs and the user-chosen pack source. The pack source is contacted only by the pack client, while a job runs (§4, §7.7).
- **Native routing:** Valhalla config never contains `tile_url`, and the engine is never given the app's OkHttp (§4).
- **Keys:** no private signing key is committed. Tests generate keys at run time. The committed `packs/schema/signature-vector.json` holds only a public key, a message and a signature (§5).
- **Copy:** use the exact strings in §7.7, §7.8 and §8.2 verbatim. Units follow the Units setting, as v1 does.
- **UI:** each UI task follows the v2 mockup (Task 2) and keeps v1 rules: 64 dp driving targets, 48 dp minimum elsewhere, TalkBack labels, sentence case.
- **Formats:** manifest/catalog `format` = 1. Segment key prefix `pn-seg-v1`. Compression `none` or `gzip` only. Every release asset is under 2 GiB.
- **Version:** the app becomes `2.0.0` (`core/Version.kt`, Task 50).
- **Tests run here:**
  - core JVM, app Robolectric, pytest and cargo tests run in this container;
  - valhalla-mobile native calls and androidTest run on a device or emulator only, and are recorded in `android/VERIFY-v2.md`.

## Review Focus

1. **A download interrupted at any byte** (app killed, airplane mode, server answers 200 to a Range request) resumes or restarts cleanly. It never installs a file whose hash wasn't checked. Owned by Task 6 (`resumesAfterTruncation`, `rangeIgnoredRestartsFromZero`) and Task 8 (`killedMidInstallKeepsOldPack`).
2. **Running out of disk mid-unpack** leaves the old pack working and frees the partial files. Owned by Task 7 (`diskFullDuringCommitRollsBack`).
3. **A pack style or config that would reach the network.** A pipeline bug that left an `http(s)://` URL in the style, or a `tile_url` in the Valhalla config, is refused, not loaded. Owned by Task 12 (`refusesHttpUrls`) and Task 16 (`neverHasTileUrl`).
4. **A route request with a stop outside the pack** (or a reroute that drifts past the buffer) goes to the full server if one covers it, or shows "This trip goes outside your maps…". It never sends to a hub-only server and never crashes. Owned by Task 19 (`stopOutsidePackFallsBackOrRefuses`).
5. **Search input with punctuation, an FTS5 operator or quotes** (`"`, `*`, `-`, `NEAR`, `AND`, `(`) returns results or nothing. It never throws an SQLite syntax error. Owned by Task 22 (`ftsOperatorsAreEscaped`).

---

## Phase P1: pack format, download and verify, local map

Merge gate: after this phase the app can download or import a signed pack from Settings → Maps and draw its map offline. Server mode is unchanged.

### Task 1: Shared pack schema files and test vectors

**Files:**
- Create: `packs/schema/data.sql`, `packs/schema/search.sql` (exact DDL from §7.2), `packs/schema/manifest.schema.json` (JSON Schema draft 2020-12 for the manifest and catalog of §7.2), `packs/schema/segment-key-vectors.json`, `packs/schema/signature-vector.json`, `packs/schema/make_vectors.py`, `packs/README.md` (what each file is, and that both languages test against them)
- Test: `bundle/tests/test_pack_schema.py`
- Modify: `bundle/tests/requirements.txt` (add `cryptography`, `jsonschema`, `shapely`, `pmtiles`, pinned to the latest stable versions)

**Interfaces:**
- Produces:
  - `segment-key-vectors.json`: `[{"way_id": int, "shape": [[lon, lat], ...], "key": "16hex"}]`, at least 6 cases: a 2-point shape, a 3-point shape, a negative zero, a loop in both directions (keys differ), a coordinate that rounds at the 6th decimal, and a large way id.
  - `signature-vector.json`: `{"key_id": "test-vector", "public_key": "<b64 32>", "message_b64": "...", "sig_file": {"alg": "ed25519", "key_id": "test-vector", "sig": "<b64 64>"}}`.

- [ ] **Step 1: Write the failing test.** `test_pack_schema.py`:
  - `test_sql_files_create_cleanly`: executes both `.sql` files on `sqlite3.connect(":memory:")`, then `INSERT INTO entries_fts(entries_fts) VALUES('rebuild')`.
  - `test_signature_vector_verifies`: uses `cryptography` `Ed25519PublicKey.from_public_bytes(...).verify(...)`.
  - `test_signature_vector_rejects_flipped_byte`.
  - `test_segment_vectors_match_reference`: recomputes with the reference function inside `make_vectors.py` (`reference_key(way_id, shape) -> str`, implementing §7.2's formula).
  - `test_manifest_schema_accepts_example` and `test_manifest_schema_rejects_dotdot_name`.
- [ ] **Step 2: Run `$PY test_pack_schema.py`.** Expected: FAIL (files missing).
- [ ] **Step 3: Write the files.** `make_vectors.py --write` generates both vector files. It creates a fresh Ed25519 key in memory, signs, writes only the public part, and never writes the private key. Commit the generated output.
- [ ] **Step 4: Run `$PY test_pack_schema.py`.** Expected: PASS.
- [ ] **Step 5: Commit** `packs/ bundle/tests/test_pack_schema.py bundle/tests/requirements.txt` with the message "packs: shared schema and cross-language test vectors".

### Task 2: v2 UX mockup (design before UI code, owner's standing rule)

**Files:**
- Modify: `docs/design/2026-12-14-app-ux-design.md` (new "## 13. v2 additions": components, interaction rules, copy, TalkBack labels, accessibility results)
- Create: `docs/design/app-mockup/screens/v2-*.html` (one per screen), and link them from `docs/design/app-mockup/index.html`

Screens, day and night:
- Welcome (new promise line)
- Get your map
- Download disclosure sheet (GitHub, custom host)
- Downloading (progress, paused)
- Install failed/rolled back
- Reports and traffic (optional)
- Maps (installed, update available, checking)
- Pack details (live-traffic mode line)
- Download source
- Trusted map keys (warning)
- Map with chip "Georgia map, on this phone"
- Map with migration card, and with the 60-day notice
- Search with the "Searches stay on this phone." note and the "Search {server} instead" row
- Route outside your maps
- Driving with no hub (no Report button)
- What We Send for no hub / hub / hub + full server

- [ ] **Step 1:** Load and apply, as v1.1 did:
  - `design-skills:ux-writing` (copy, using §7.7/§8.2 text verbatim);
  - `design-skills:interaction-design` (download, pause and rollback states);
  - `frontend-design:frontend-design` (keep the tokens of design §3);
  - `design-skills:accessibility-audit` (target-size and accessible-name sweep, contrast for any new pairs);
  - `design-skills:design-critique` (critique, then fixes).
- [ ] **Step 2:** Write the mockup screens and section 13. Record any copy changes the critique makes as stand-in decisions in `docs/decisions/owner-proxy-log.md`.
- [ ] **Step 3: Verify.** Open each screen file (`python3 -m http.server` in `docs/design/app-mockup`, then the Playwright sweep script from v1, `docs/design/app-mockup/` README). Every control is ≥ 48 dp (driving ≥ 64 dp) and has a name. Record the result in section 13.
- [ ] **Step 4: Commit** with the message "design: v2 offline-first screens and copy".

### Task 3: Pack models and strict parsing (core)

**Files:**
- Create: `android/core/src/main/kotlin/org/privatenav/core/pack/PackModels.kt`
- Test: `android/core/src/test/kotlin/org/privatenav/core/pack/PackModelsTest.kt`, resources `pack/manifest.json`, `pack/catalog.json` (copies of §7.2's examples, with the arrays filled in)

**Interfaces:**
- Produces (package `org.privatenav.core.pack`):

```kotlin
@Serializable data class Catalog(val format: Int, val updated: String, val packs: List<CatalogEntry>)
@Serializable data class CatalogEntry(val id: String, val name: String, val version: String, val manifest: String,
    @SerialName("download_bytes") val downloadBytes: Long, @SerialName("disk_bytes") val diskBytes: Long, val bbox: List<Double>)
@Serializable data class Manifest(val format: Int, val id: String, val name: String, val version: String,
    @SerialName("built_at") val builtAt: String, @SerialName("osm_timestamp") val osmTimestamp: String,
    @SerialName("pipeline_commit") val pipelineCommit: String, @SerialName("valhalla_version") val valhallaVersion: String,
    val coverage: JsonObject, @SerialName("routing_area") val routingArea: JsonObject,
    val features: PackFeatures = PackFeatures(), val probe: Probe? = null, val attribution: String, val files: List<PackFile>) {
  fun file(role: String): PackFile?
  val phoneFiles: List<PackFile>   // phone == true
}
@Serializable data class PackFeatures(@SerialName("camera_alerts") val cameraAlerts: Boolean = false)
@Serializable data class Probe(val from: List<Double>, val to: List<Double>, val segments: List<String>)
@Serializable data class PackFile(val role: String, val name: String, val url: String, val bytes: Long, val sha256: String,
    val compression: String = "none", @SerialName("unpacked_bytes") val unpackedBytes: Long? = null,
    @SerialName("unpacked_sha256") val unpackedSha256: String? = null, val phone: Boolean = true) {
  val installedSha256: String; val installedBytes: Long
}
@Serializable data class PackSignature(val alg: String, @SerialName("key_id") val keyId: String, val sig: String)
class PackFormatException(msg: String) : IOException(msg)
object PackFormat {
  fun parseCatalog(bytes: ByteArray): Catalog
  fun parseManifest(bytes: ByteArray): Manifest
  fun parseSignature(bytes: ByteArray): PackSignature
}
```

- [ ] **Step 1: Write the failing tests.** In `PackModelsTest`:
  - `parsesExampleManifest`: `id == "georgia"`, `phoneFiles` has no `role == "hub"`, `file("routing")!!.installedSha256 == unpackedSha256`.
  - `refusesFormat2`.
  - `refusesNameWithDotDotOrLeadingSlash` (for both `name` and `url`).
  - `refusesBadSha`: not 64 lowercase hex.
  - `refusesGzipWithoutUnpackedFields`.
  - `refusesUnknownCompression`.
  - `refusesUnknownRole`. The known roles are `tiles routing traffic admins search data style hub license`.
  - `refusesNegativeOrHugeBytes`: more than 2 GiB for `bytes`, more than 8 GiB for `unpacked_bytes`.
  - `ignoresUnknownKeys`.
  - Each refusal throws `PackFormatException`.
- [ ] **Step 2: Run** `$G :core:test --tests 'org.privatenav.core.pack.PackModelsTest'`. Expected: FAIL (unresolved).
- [ ] **Step 3: Implement.** Use `ServerJson` for decoding, then a `validate()` pass with the rules above.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: pack manifest and catalog models".

### Task 4: Ed25519 verification and pinned keys (core)

**Files:**
- Create: `core/pack/SignatureVerifier.kt`, `core/pack/PackKeys.kt`
- Modify: `android/gradle/libs.versions.toml` (add `bouncycastle = "<latest stable 1.8x>"`, library `bcprov = { group = "org.bouncycastle", name = "bcprov-jdk18on" }`), `android/core/build.gradle.kts` (`implementation(libs.bcprov)`), `android/app/proguard-rules.pro` (keep `org.bouncycastle.math.ec.rfc8032.**` and `org.bouncycastle.crypto.signers.Ed25519Signer`)
- Test: `core/pack/SignatureVerifierTest.kt`, resource: a copy of `packs/schema/signature-vector.json`. The Gradle `processTestResources` copies it from `../../packs/schema/`, so there is one source.

**Interfaces:**
- Produces:

```kotlin
class SignatureVerifier(private val keys: Map<String, ByteArray>) {
  /** True only when sigFile parses, alg == "ed25519", its key_id is known and the signature checks. */
  fun verify(message: ByteArray, sigFile: ByteArray): Boolean
  companion object { fun withTrusted(extra: List<TrustedKey>): SignatureVerifier } // PackKeys.pinned + extra
}
@Serializable data class TrustedKey(val keyId: String, val publicKeyB64: String, val label: String)
object PackKeys {
  /** Placeholder until the owner runs tools/pack-key.sh new (spec §9). An all-zero key verifies nothing. */
  val pinned: Map<String, ByteArray>
}
```

- [ ] **Step 1: Write the failing tests.**
  - `vectorVerifies`.
  - `flippedMessageByteFails`.
  - `unknownKeyIdFails`.
  - `wrongAlgFails`.
  - `garbageSigFileFails`. It returns false and never throws.
  - `runtimeKeyRoundTrip`: generate with BC `Ed25519KeyPairGenerator`, sign, then verify through `withTrusted`.
  - `placeholderPinnedKeyVerifiesNothing`.
- [ ] **Step 2: Run** `$G :core:test --tests '*SignatureVerifierTest'`. Expected: FAIL.
- [ ] **Step 3: Implement** with `Ed25519PublicKeyParameters` and `Ed25519Signer`. Use the lightweight API only, with no `Security.addProvider`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: Ed25519 pack signature verification".

### Task 5: Pack sources and the scoped pack client (core)

**Files:**
- Create: `core/pack/PackSource.kt`
- Modify: `core/net/HttpClients.kt` (add `packHttpClient`)
- Test: `core/pack/PackSourceTest.kt`, `core/net/PackHttpClientTest.kt`

**Interfaces:**
- Produces:

```kotlin
data class PackSource(val catalogUrl: HttpUrl, val hosts: Set<String>, val label: String, val kind: Kind) {
  enum class Kind { GITHUB, CUSTOM, HUB }
  /** Resolves a relative or absolute reference; null when the result's host is not in [hosts] or not https. */
  fun resolve(base: HttpUrl, ref: String): HttpUrl?
  companion object {
    val GITHUB: PackSource // https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json,
                           // hosts github.com, objects.githubusercontent.com, release-assets.githubusercontent.com, label "GitHub"
    fun custom(url: String): PackSource?          // https only (http allowed for 10.0.2.2/localhost in debug via flag); hosts = {url.host}
    fun hubMirror(server: Server): PackSource?    // from server.info.services.packs; must be on server.host
  }
}
fun packHttpClient(source: PackSource, base: OkHttpClient? = null): OkHttpClient // privateNavHttpClient(HostAllowlist with source.hosts, base)
```

- [ ] **Step 1: Write the failing tests.**
  - `githubResolvesManifestRelativeToCatalog`: `../pack-georgia-2027-01-02/manifest.json` resolves to `https://github.com/MidnixhtW/GPS/releases/download/pack-georgia-2027-01-02/manifest.json`.
  - `resolveRefusesOtherHost`.
  - `resolveRefusesHttp`.
  - `customAllowsOnlyItsHost`.
  - `hubMirrorMustBeOnHubHost`.
  - `PackHttpClientTest.redirectToOtherHostIsBlocked`: MockWebServer at 127.0.0.1 answers 302 to `http://localhost:<port2>`, the source allows only 127.0.0.1, and the call fails with `BlockedHostException`.
  - `sendsNoCookiesNoConditionalHeadersFixedUserAgent`: inspect the recorded request.
  - `rangeHeaderIsKept`.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackSourceTest' --tests '*PackHttpClientTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** For the tests' plain-HTTP MockWebServer, `custom()` takes a parameter `allowCleartextLocal: Boolean = false`, the same pattern as `Discovery`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: pack sources and scoped pack client".

### Task 6: Resumable, verified downloader (core)

**Files:**
- Create: `core/pack/PackDownloader.kt`
- Test: `core/pack/PackDownloaderTest.kt`

**Interfaces:**
- Consumes: `PackFile`, `packHttpClient`.
- Produces:

```kotlin
class PackDownloadException(val kind: Kind, msg: String) : IOException(msg) {
  enum class Kind { NETWORK, HTTP, HASH_MISMATCH, TOO_LARGE, BLOCKED_HOST, CANCELLED }
}
class PackDownloader(private val client: OkHttpClient, private val partialDir: File) {
  suspend fun fetchSmall(url: HttpUrl, maxBytes: Long = 1_048_576): ByteArray
  /** Downloads [file] from [url] into [dest] (unpacked when gzip); verifies sha256 and size; resumes from partialDir/<sha256>.part. */
  suspend fun download(url: HttpUrl, file: PackFile, dest: File, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> })
}
```

- [ ] **Step 1: Write the failing tests.** All use MockWebServer and real gzip bytes.
  - `downloadsAndVerifiesPlain`.
  - `downloadsGzipAndVerifiesUnpacked`.
  - `resumesAfterTruncation`: the first response is cut at 40 %; the second request carries `Range: bytes=<n>-`; the server answers 206; the result is correct.
  - `rangeIgnoredRestartsFromZero`: the server answers 200 to a Range request, and the file ends up correct and not doubled.
  - `contentRangeMismatchRestarts`.
  - `compressedHashMismatchDeletesPartial`: `HASH_MISMATCH`, and the `.part` file is gone.
  - `unpackedHashMismatchLeavesNoDest`.
  - `bodyLargerThanManifestStopsEarly`: `TOO_LARGE`, and no more than `bytes + 64 KiB` is read.
  - `gzipBombStopsAtUnpackedBytes`.
  - `fetchSmallRefusesOverLimit`.
  - `cancellationKeepsPartialForResume`.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackDownloaderTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Stream with `DigestInputStream`/`MessageDigest("SHA-256")`.
  - A resume re-hashes the existing `.part` prefix first.
  - Unpack with `GZIPInputStream` into `dest.tmp`, counting bytes and hashing as it goes.
  - When everything checks, `Files.move(ATOMIC_MOVE)`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: resumable verified pack downloader".

### Task 7: Pack store: layout, atomic switch, rollback, reuse (core)

**Files:**
- Create: `core/pack/PackStore.kt`
- Test: `core/pack/PackStoreTest.kt`

**Interfaces:**
- Produces:

```kotlin
data class InstalledPack(val id: String, val version: String, val dir: File, val manifest: Manifest) {
  fun file(role: String): File   // dir/<PackFile.name>; style role → dir/style/ (tar unpacked)
  val styleDir: File; val trafficPristine: File
}
class PackStore(private val root: File) {   // root = filesDir/packs
  val partialDir: File
  fun installed(): List<InstalledPack>
  fun current(id: String): InstalledPack?
  fun previous(id: String): InstalledPack?
  fun staging(id: String, version: String): File          // root/<id>/<version>.staging
  fun reusable(id: String, f: PackFile): File?             // a file in current(id) with same installedSha256, verified by size
  fun linkOrCopy(from: File, to: File)
  /** Writes manifest+sig into staging, unpacks style.tar to style/, renames staging→<version>, swaps the current pointer atomically. */
  fun commit(id: String, version: String, manifestBytes: ByteArray, sigBytes: ByteArray): InstalledPack
  fun confirm(id: String)      // deletes the previous version
  fun rollback(id: String)     // pointer back to previous, deletes the failed version
  fun delete(id: String)
  fun cleanStale()             // removes *.staging, orphan versions and partials older than 7 days
  companion object { fun requiredBytes(m: Manifest, reused: Set<String>): Long } // Σ bytes + Σ installedBytes of non-reused, ×1.1
}
```

- [ ] **Step 1: Write the failing tests.**
  - `commitThenCurrent`.
  - `secondCommitKeepsPreviousUntilConfirm`.
  - `rollbackRestoresPrevious`.
  - `pointerIsAtomic`: write `current.tmp`, then `ATOMIC_MOVE`; a leftover `current.tmp` is ignored by `installed()`.
  - `diskFullDuringCommitRollsBack`: inject a `FileOps` fake whose copy throws `IOException("ENOSPC")`; the previous pack is still current, and staging is removed.
  - `reusableMatchesByHash`.
  - `styleTarUnpackedSafely`: a tar entry `../x` is refused.
  - `requiredBytesMath`: the §7.7 numbers with 10 %.
  - `cleanStaleRemovesStaging`.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackStoreTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Read the tar with a ~60-line minimal POSIX ustar reader, `core/pack/Tar.kt`, which Task 9 reuses: regular files only, no links, and names checked like `PackFile.name`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: pack store with atomic install and rollback".

### Task 8: Pack installer (catalog, anti-rollback, install flow) (core)

**Files:**
- Create: `core/pack/PackInstaller.kt`
- Test: `core/pack/PackInstallerTest.kt`, plus `core/testing/FixturePacks.kt` (test helper: builds a tiny signed pack in a temp dir with runtime keys; files are random bytes, the style is a tiny tar containing `style.json`)

**Interfaces:**
- Consumes: Tasks 3-7.
- Produces:

```kotlin
sealed interface InstallProgress { data class Downloading(val file: String, val done: Long, val total: Long) : InstallProgress; data object Verifying : InstallProgress }
class PackInstaller(
  private val store: PackStore,
  private val verifier: () -> SignatureVerifier,
  private val downloader: (PackSource) -> PackDownloader,
  private val freeBytes: () -> Long,
  private val seen: CatalogSeen,   // interface { fun get(url: String): String?; fun put(url: String, updated: String) }
) {
  suspend fun catalog(source: PackSource): Catalog                 // sig must verify; updated >= seen
  suspend fun manifest(source: PackSource, entry: CatalogEntry): Pair<Manifest, ByteArray /*sig*/>
  suspend fun install(source: PackSource, entry: CatalogEntry, allowOlder: Boolean = false, progress: (InstallProgress) -> Unit = {}): InstalledPack
}
class PackInstallException(val reason: Reason) : IOException(reason.name) {
  enum class Reason { BAD_SIGNATURE, OLDER_CATALOG, OLDER_PACK, NOT_ENOUGH_SPACE, ID_MISMATCH, DOWNLOAD }
}
```

- [ ] **Step 1: Write the failing tests.** All use MockWebServer serving `FixturePacks`.
  - `installsSignedPack`.
  - `refusesUnsignedCatalog`.
  - `refusesManifestSignedByUnknownKey`.
  - `refusesOlderCatalogThanSeen`.
  - `refusesOlderPackUnlessAllowed`.
  - `refusesWhenNotEnoughSpace`. Nothing is downloaded: the server records 0 file requests.
  - `updateReusesUnchangedFiles`: only changed files are requested.
  - `manifestIdMustMatchEntry`.
  - `killedMidInstallKeepsOldPack`: cancel the coroutine during the second file; `store.current` is still the old version; a restart and `install` again resumes.
  - `refusesIncompatibleValhalla`: a manifest `valhalla_version` whose major.minor differs from `BuildConfig`-supplied `engineValhallaVersion` (constructor parameter; app passes the version valhalla-mobile 0.6.6 bundles, recorded in Task 14) is refused with `Reason.INCOMPATIBLE` (add to the enum).
- [ ] **Step 2: Run** `$G :core:test --tests '*PackInstallerTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** `install()` checks space first (`PackStore.requiredBytes`). It downloads each phone file to `staging/<name>`, reusing unchanged files, then calls `commit` (not `confirm`; the app confirms after its checks, Task 11).
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: pack installer with signature and rollback checks".

### Task 9: Import a `.pnpack` file (core)

**Files:**
- Create: `core/pack/PackImport.kt`
- Test: `core/pack/PackImportTest.kt`

**Interfaces:**
- Produces: `suspend fun PackInstaller.importTar(input: InputStream, allowOlder: Boolean = false, progress: (InstallProgress) -> Unit = {}): InstalledPack`. It streams the tar. The first two entries must be `manifest.json` and `manifest.json.sig`, and the signature is checked before any file is written. Each later entry is matched by `url` name, hashed and unpacked through the same code as the downloader (refactor the shared `verifyAndUnpack(input, file, dest)` out of `PackDownloader`).

- [ ] **Step 1: Write the failing tests.**
  - `importsFixtureTar`.
  - `refusesTarWhoseFirstEntryIsNotManifest`.
  - `refusesBadSignatureBeforeWritingFiles`: staging is empty.
  - `refusesUnknownEntry`.
  - `refusesMissingFile`.
  - `refusesHashMismatch`.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackImportTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: import packs from a .pnpack file".

### Task 10: Pack registry and settings fields (core)

**Files:**
- Create: `core/pack/PackRegistry.kt`
- Modify: `core/settings/Settings.kt`
- Test: `core/pack/PackRegistryTest.kt`, `core/settings/SettingsTest.kt` (add cases)

**Interfaces:**
- Produces:

```kotlin
class PackRegistry(val packs: List<InstalledPack>) {
  fun packAt(p: LatLng): InstalledPack?                 // coverage contains p; ties → newest built_at
  fun packForTrip(points: List<LatLng>): InstalledPack? // one pack whose routing_area contains all points
  fun covers(p: LatLng): Boolean
  val isEmpty: Boolean
  companion object { val EMPTY: PackRegistry }
}
```

- New `Settings` fields, all with defaults:
  - `packSourceUrl: String? = null` (null means GitHub)
  - `wifiOnly: Boolean = true`
  - `autoUpdateChecks: Boolean = false`
  - `trustedKeys: List<TrustedKey> = emptyList()`
  - `disclosedSources: List<String> = emptyList()` (catalog URLs whose disclosure sheet was accepted)
  - `catalogSeen: Map<String, String> = emptyMap()`
  - `lastPackId: String? = null`
  - `trafficModes: Map<String, String> = emptyMap()` (key `"<id>@<version>"`; values `live | reopen | off`)
  - `migrationCardShown: Boolean = false`
  - `staleNoticeShownFor: String? = null`

- [ ] **Step 1: Write the failing tests.**
  - `packAtUsesCoverage`.
  - `tripNeedsOnePackForAllPoints`: start in GA, stop in a different fixture pack, returns null.
  - `bufferAreaCountsForTrip`.
  - `newestWinsOnOverlap`.
  - `SettingsTest.v11JsonDecodesWithV2Defaults`: decode a stored v1.1 settings JSON string and check every new default.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackRegistryTest' --tests '*SettingsTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Reuse `Coverage.parse` for both polygons.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: pack registry and v2 settings".

### Task 11: App pack manager, worker and backup exclusion

**Files:**
- Create: `app/packs/PackManager.kt`, `app/packs/PackWorker.kt`
- Modify: `app/AppGraph.kt` (construct `PackStore(File(filesDir, "packs"))`, `PackManager`), `AndroidManifest.xml` (WorkManager foreground service type `dataSync`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`), `res/xml/backup_rules.xml` and `data_extraction_rules.xml` (exclude `packs/` and the no-backup `traffic/`), `libs.versions.toml` and `app/build.gradle.kts` (`androidx.work:work-runtime-ktx`, latest stable), `app/data/SettingsStore.kt` (`CatalogSeen` backed by settings)
- Test: `app/src/test/.../packs/PackManagerTest.kt`

**Interfaces:**
- Consumes: `PackInstaller`, `PackRegistry`, `PackSource`.
- Produces:

```kotlin
sealed interface PackJob { data object Idle; data class Running(val id: String, val progress: InstallProgress); data class Paused(val id: String);
  data class Failed(val id: String, val reason: PackInstallException.Reason?); data class RolledBack(val id: String, val keptVersion: String) }
class PackManager(graph-deps...) {
  val registry: StateFlow<PackRegistry>
  val job: StateFlow<PackJob>
  fun source(): PackSource                         // from settings.packSourceUrl
  fun needsDisclosure(source: PackSource): Boolean // catalogUrl not in settings.disclosedSources
  suspend fun acceptDisclosure(source: PackSource)
  suspend fun availablePacks(): List<CatalogEntry> // throws if needsDisclosure (never contacts before)
  fun download(entry: CatalogEntry, overMobileData: Boolean)  // enqueues PackWorker (unique work "pack-<id>")
  fun pause(id: String); fun resume(id: String); fun cancel(id: String)
  suspend fun import(uri: Uri)
  suspend fun delete(id: String)
  /** After commit: open search.sqlite and data.sqlite, build the local style, and (from P2) route the probe; confirm or rollback. */
  suspend fun checkAndConfirm(pack: InstalledPack): Boolean
}
```

- [ ] **Step 1: Write the failing tests** (Robolectric, WorkManager test helpers `WorkManagerTestInitHelper`, MockWebServer with `FixturePacks`).
  - `availablePacksRefusesBeforeDisclosure`: the server records 0 requests.
  - `downloadThenRegistryHasPack`.
  - `wifiOnlyConstraintUnmetered`: the WorkInfo constraints have `NetworkType.UNMETERED`.
  - `failedCheckRollsBackAndReportsKeptVersion`.
  - `deleteRemovesFilesAndRegistryEntry`.
  - `backupRulesExcludePacks`: parse the XML and assert `domain="file" path="packs"`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*PackManagerTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** The worker calls `setForeground(ForegroundInfo(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC))`. Its notification text is "Downloading the Georgia map" with a progress bar, plus Pause and Cancel actions.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: pack manager and download worker".

### Task 12: Local map style and map source choice

**Files:**
- Create: `core/map/LocalStyle.kt`, `core/services/MapSource.kt`
- Modify: `app/map/MapStyleLoader.kt` (add `loadLocal(pack: InstalledPack, dark: Boolean): BaseStyle`), `app/map/LiveMap.kt` and `app/ui/map/MapViewModel.kt` (use `chooseMap`; set `settings.lastPackId`)
- Test: `core/map/LocalStyleTest.kt`, `core/services/MapSourceTest.kt`, `app/.../map/MapStyleLoaderTest.kt` (add cases)

**Interfaces:**
- Produces:

```kotlin
object LocalStyle {
  /** Rewrites placeholders pmtiles://{tiles}, {glyphs}, {sprite} to file:// paths under the pack. Throws PackFormatException on any http(s) URL left. */
  fun build(template: JsonObject, pack: InstalledPack): JsonObject
}
sealed interface MapSource { data class Local(val pack: InstalledPack) : MapSource; data class Remote(val styleUrl: String) : MapSource; data object None : MapSource }
fun chooseMap(packs: PackRegistry, center: LatLng?, lastPackId: String?, serving: Server?): MapSource
```

- [ ] **Step 1: Write the failing tests.**
  - `rewritesSourceToPmtilesFile`: the source url is `pmtiles://file://<abs>/tiles.pmtiles`.
  - `rewritesGlyphsAndSprite`.
  - `refusesHttpUrls`: one test each for a source, a glyphs URL, a sprite URL and an `http` value nested in a layer expression's `"url"`.
  - `nightStyleStillApplies`: run `NightStyle.apply` on the result, which changes the background color.
  - `MapSourceTest`:
    - `packUnderCenterWins`;
    - `lastPackWhenCenterOutside`;
    - `serverStyleOnlyWithoutPacks`;
    - `noneWithNothing`.
  - `outsideLabelNamesPack`: the hatched outside-area layer's label is "Outside your Georgia map" when the source is Local (app test in `MapStyleLoaderTest`).
- [ ] **Step 2: Run** `$G :core:test --tests '*LocalStyleTest' --tests '*MapSourceTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the core tests above and `$G :app:testDebugUnitTest --tests '*MapStyleLoaderTest'`. Expected: PASS.
- [ ] **Step 5: Commit** with the message "map: local pack style via pmtiles://file".

### Task 13: Maps screen, disclosure sheet, import, trusted keys

**Files:**
- Create: `app/ui/maps/MapsScreen.kt`, `app/ui/maps/MapsViewModel.kt`, `app/ui/maps/DisclosureSheet.kt`, `app/ui/maps/PackDetailsScreen.kt`, `app/ui/maps/SourceScreen.kt`, `app/ui/maps/TrustedKeysScreen.kt`
- Modify: `app/AppRouter.kt` (routes), `app/ui/settings/SettingsScreen.kt` (top row "Maps"), `app/ui/settings/WhatWeSendScreen.kt` and `res/values/strings.xml` (add the §8.2 row "When you download or update a map", always shown; full rewrite in Task 48)
- Test: `app/.../ui/maps/MapsScreenTest.kt`, `app/.../a11y/*` (add the new screens to the sweeps)

- [ ] **Step 1: Write the failing tests.**
  - `disclosureShownBeforeFirstCatalogRead`: tapping "Get maps" with an undisclosed source shows the sheet text from §7.7 with `{host}` = "GitHub", and MockWebServer has 0 requests.
  - `acceptingDisclosureListsPacks`.
  - `customSourceDisclosureNamesHost`.
  - `sourceChangeShowsDisclosureAgain`.
  - `freeSpaceTextFromManifest`: "About 900 MB. Needs about 1.4 GB free while it installs.", formatted from the catalog entry.
  - `downloadOverMobileDataNeedsExplicitTap`.
  - `rolledBackMessage`: "The new Georgia map didn't pass its checks. Still using the map from {date}."
  - `trustedKeyAddShowsWarning`.
  - `whatWeSendHasDownloadRow`.
  - The a11y sweeps for labels and targets pass.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*MapsScreenTest' --tests '*a11y*'`. Expected: FAIL.
- [ ] **Step 3: Implement** to the Task 2 mockup. Import uses `ActivityResultContracts.OpenDocument(arrayOf("application/x-tar", "application/octet-stream"))`.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Phase gate.** Run `$G :core:test :app:testDebugUnitTest :app:assembleDebug` and `tools/check-apk.sh app/build/outputs/apk/debug/app-universal-debug.apk`. Expected: all green.
- [ ] **Step 6: Commit** with the message "app: Maps screen with download disclosure and import".

---

## Phase P2: on-device routing

Merge gate: trips inside a pack are routed on the phone. Trips outside one fall back to a full server or get the "outside your maps" message. The native part is checked on a device.

### Task 14: valhalla-mobile dependency and APK checks

**Files:**
- Modify: `libs.versions.toml` (`valhallaMobile = "0.6.6"`, `valhalla-mobile = { group = "io.github.rallista", name = "valhalla-mobile", version.ref = "valhallaMobile" }`), `app/build.gradle.kts` (`implementation`; `packaging { jniLibs { useLegacyPackaging = false } }`), `settings.gradle.kts` (`mavenCentral()` content filter: `includeGroup("io.github.rallista")`, so the rate-limited Central is asked only for it), `android/tools/check-apk.sh`
- Create: `android/app/src/main/assets/valhalla-base.json`, `android/tools/make-valhalla-base.sh` (runs `valhalla_build_config` from the bundle venv's pyvalhalla 3.9.3, deletes `mjolnir.tile_url`, sets logging off, writes the asset)

- [ ] **Step 1:** Extend `check-apk.sh` with two checks. **Alignment:** every `lib/*/*.so` has a 16 KB LOAD alignment, read with `llvm-readelf -l` or Python `elftools`, whichever the script already relies on. If neither is present it errors out, never skips silently. **Size:** the per-ABI APK is under 60 MB. Run it on the current debug APK. Expected: PASS (no `.so` files yet).
- [ ] **Step 2:** Add the dependency. Run `$G :app:assembleDebug`, then `tools/check-apk.sh` on the arm64 APK. Expected: PASS. If the alignment check fails, stop and record it in `android/VERIFY-v2.md` as blocking. The fallback is building valhalla-mobile from source with `-Wl,-z,max-page-size=16384`, which is a new task.
- [ ] **Step 3:** Run `tools/make-valhalla-base.sh`. Then `python3 -c "import json;c=json.load(open('android/app/src/main/assets/valhalla-base.json'));assert 'tile_url' not in c['mjolnir']"`. Expected: exit 0.
- [ ] **Step 4: Commit** with the message "app: add valhalla-mobile with APK alignment and size checks".

### Task 15: Engine interface and cache (app)

**Files:**
- Create: `app/routing/ValhallaEngine.kt`, `app/routing/EngineCache.kt`
- Test: `app/.../routing/EngineCacheTest.kt`

**Interfaces:**
- Produces:

```kotlin
interface ValhallaEngine : Closeable { fun route(requestJson: String): String }
class MobileValhallaEngine(configFile: File) : ValhallaEngine  // wraps the AAR's actor; passes an always-failing HTTP client if the constructor needs one
class EngineCache(private val factory: (InstalledPack) -> ValhallaEngine) {
  suspend fun <T> use(pack: InstalledPack, block: (ValhallaEngine) -> T): T   // one engine per id@version, calls serialized by a Mutex, on Dispatchers.Default
  suspend fun reopen(pack: InstalledPack)
  fun close(id: String)   // on delete/replace
}
```

- [ ] **Step 1: Write the failing tests** with a fake engine:
  - `oneEnginePerVersion`;
  - `callsAreSerialized`: two concurrent `use` calls never overlap (an atomic counter stays ≤ 1);
  - `reopenClosesAndRecreates`;
  - `closeOnDelete`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*EngineCacheTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** `MobileValhallaEngine` is not unit-tested; it is exercised in Task 19's androidTest.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: Valhalla engine interface and cache".

### Task 16: Local Valhalla config (core)

**Files:**
- Create: `core/routing/LocalValhallaConfig.kt`
- Test: `core/routing/LocalValhallaConfigTest.kt`

**Interfaces:**
- Produces: `object LocalValhallaConfig { fun build(base: JsonObject, pack: InstalledPack, trafficFile: File): JsonObject; fun write(base: JsonObject, pack: InstalledPack, trafficFile: File, dir: File): File }`. It sets:
  - `mjolnir.tile_extract` = `pack.file("routing")`
  - `mjolnir.traffic_extract` = `trafficFile`
  - `mjolnir.admin` = `pack.file("admins")`
  - `mjolnir.tile_dir` = `pack.dir/valhalla/tiles` (never created)
  - `mjolnir.max_cache_size` = 134217728
  - `mjolnir.use_lru_mem_cache` = true
  - `mjolnir.logging` and top-level `logging` = `{"type": ""}`
  - it removes `tile_url` wherever it appears.

- [ ] **Step 1: Write the failing tests.**
  - `pathsPointIntoPack`.
  - `neverHasTileUrl`: the base contains `mjolnir.tile_url = "http://x"`, and the result has no `tile_url` key at any depth.
  - `loggingOff`.
  - `cacheSize`.
- [ ] **Step 2: Run** `$G :core:test --tests '*LocalValhallaConfigTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: on-device Valhalla config".

### Task 17: Local route provider (app)

**Files:**
- Create: `app/routing/LocalRouteProvider.kt`
- Test: `app/.../routing/LocalRouteProviderTest.kt`, resource `valhalla-osrm-response.json` (a captured `/route` OSRM-format response; reuse the existing route fixture if one exists in `FerrostarMappingTest`)

**Interfaces:**
- Consumes: `EngineCache`, `InstalledPack`, the existing `optionsJson: (Int) -> String`.
- Produces: `class LocalRouteProvider(engines: EngineCache, pack: () -> InstalledPack?, optionsJson: (stopCount: Int) -> String) : CustomRouteProvider`. It throws `NoRouterException` when `pack()` is null.

- [ ] **Step 1: Write the failing tests.**
  - `passesFerrostarBodyThrough`: the fake engine records its input; the JSON has `costing == "auto"`, the `exclude_polygons` from options, and `format == "osrm"`.
  - `parsesEngineReply`: returns ≥ 1 `Route`.
  - `engineErrorBecomesIOException`: Valhalla error JSON `{"error_code":442,...}` gives `RouteHttpException(442)`.
  - `noPackThrowsNoRouter`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*LocalRouteProviderTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** The adapter is built with `WellKnownRouteProvider.Valhalla("http://local.invalid/route", "auto", optionsJson(n))`; the URL is never fetched.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: local route provider".

### Task 18: Choosing local or server routing (core + app)

**Files:**
- Create: `core/services/RouteChoice.kt`, `app/routing/SwitchingRouteProvider.kt`
- Modify: `app/routing/NavigationEngine.kt` (use `SwitchingRouteProvider`; set `core.minimumTimeBeforeRecalculation` before each recalculation: 5 s for Local, 15 s for Server), `app/AppGraph.kt` (`insideCoverage` = pack registry covers OR server registry covers), `app/ui/preview/RoutePreviewViewModel.kt` and `strings.xml` ("This trip goes outside your maps. Directions work within Georgia and up to about 15 miles past its border." In kilometers: "about 25 km")
- Test: `core/services/RouteChoiceTest.kt`, `app/.../routing/SwitchingRouteProviderTest.kt`, `app/.../ui/preview/RoutePreviewTest.kt` (add cases)

**Interfaces:**
- Produces:

```kotlin
sealed interface RouteChoice { data class Local(val pack: InstalledPack) : RouteChoice; data class Server(val server: org.privatenav.core.server.Server) : RouteChoice; data object Outside : RouteChoice }
fun chooseRoute(packs: PackRegistry, servers: ServerRegistry, points: List<LatLng>): RouteChoice  // full servers only (info.services.routing != null)
```

- [ ] **Step 1: Write the failing tests.**
  - `insidePackIsLocal`.
  - `localWinsOverServer`.
  - `stopOutsidePackFallsBackOrRefuses`: with a full server covering, the result is Server; with only a hub covering, Outside.
  - `hubOnlyServerNeverRoutes`.
  - `SwitchingRouteProviderTest.rerouteFloor5sLocal15sServer`.
  - `RoutePreviewTest.outsideMapsMessage`: the exact copy in miles and in km.
- [ ] **Step 2: Run** `$G :core:test --tests '*RouteChoiceTest'` and `$G :app:testDebugUnitTest --tests '*SwitchingRouteProviderTest' --tests '*RoutePreviewTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** `Services.routing` becomes nullable in Task 40. Until then, `chooseRoute` treats every saved server as full.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "routing: prefer on-device routes inside a pack".

### Task 19: Fixture pack for device tests and the androidTest route check

**Files:**
- Create: `android/tools/make-fixture-pack.sh`, `android/app/src/androidTest/assets/fixture-pack/*` (generated, committed), `android/app/src/androidTest/kotlin/org/privatenav/app/LocalRoutingDeviceTest.kt`, `android/VERIFY-v2.md` (the device checklist from §12, with empty result fields)
- Modify: `app/build.gradle.kts` (`androidTestImplementation` junit and runner, `testInstrumentationRunner`)

- [ ] **Step 1:** Write `make-fixture-pack.sh`. For P2 it runs `bundle/tests/.venv/bin/python -c` with `privatenav_setup.routing.build_routing` on `bundle/tests/fixtures/sample.osm` (converted to PBF the way the `conftest.sample_pbf` fixture does it). It writes `valhalla/tiles.tar`, `traffic.tar`, `admins.sqlite`, a manifest whose other roles are tiny placeholder files, and a runtime-key signature, with the public key in `fixture-pack/test-key.json`. Task 35 switches it to the full pipeline. Run it. Expected: the directory exists and is < 2 MB.
- [ ] **Step 2:** Write `LocalRoutingDeviceTest`:
  - `routesOnFixture`: install the fixture through `PackInstaller.importTar`, trusting `test-key.json`, then route between two node coordinates of `sample.osm` (way 100 start to end). The route is non-empty, and its distance is within 5 % of the server-mode route recorded in `bundle/tests` (`test_routing_index`).
  - `configHasNoTileUrl`: read the written config file.
- [ ] **Step 3:** `$G :app:compileDebugAndroidTestKotlin`. Expected: BUILD SUCCESSFUL (it compiles here). On an emulator or device: `$G :app:connectedDebugAndroidTest`. Expected: PASS. Record the result in `VERIFY-v2.md` check 2. If no device is available, mark it "not run" with the date.
- [ ] **Step 4: Commit** with the message "test: fixture pack and on-device routing check".

---

## Phase P3: on-device search

Merge gate: with a pack installed, search runs locally with the "Searches stay on this phone." note. Server search is used only when the user taps for it or has no pack.

### Task 20: Bundled SQLite driver and pack DB opener (core)

**Files:**
- Create: `core/pack/PackDb.kt`
- Modify: `libs.versions.toml` (`sqlite` = latest stable `androidx.sqlite` from Google Maven, libraries `sqlite` and `sqlite-bundled`), `core/build.gradle.kts` (`implementation(libs.sqlite.bundled)`, which resolves to the JVM variant in core), `app/build.gradle.kts` (the same, for the Android variant)
- Test: `core/pack/PackDbTest.kt`

**Interfaces:**
- Produces:

```kotlin
class PackDb private constructor(private val conn: SQLiteConnection) : Closeable {
  fun <T> query(sql: String, args: List<Any?> = emptyList(), row: (SQLiteStatement) -> T): List<T>
  companion object {
    fun open(file: File): PackDb          // read-only, BundledSQLiteDriver, flags SQLITE_OPEN_READONLY
    fun createForTest(file: File, schemaSql: String): PackDb  // test helper, read-write
  }
}
```

- [ ] **Step 1: Write the failing tests.**
  - `fts5Available`: `CREATE VIRTUAL TABLE t USING fts5(a)` succeeds through the bundled driver.
  - `schemaFilesLoad`: `packs/schema/search.sql` and `data.sql` load. Copy them in via `processTestResources` from `../../packs/schema`, as in Task 4.
  - `openIsReadOnly`: an INSERT after `open` throws.
- [ ] **Step 2: Run** `$G :core:test --tests '*PackDbTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: bundled SQLite pack database access".

### Task 21: Query normalization and MATCH building (core)

**Files:**
- Create: `core/search/SearchQuery.kt`
- Test: `core/search/SearchQueryTest.kt`

**Interfaces:**
- Produces:

```kotlin
data class ParsedQuery(val words: List<String>, val numbers: List<String>)
object SearchQuery {
  fun parse(raw: String): ParsedQuery   // lowercase, NFKD diacritics removed, split on non-letter/digit, drop empty; tokens of digits (optionally + one letter, "12b") → numbers
  /** FTS5 MATCH string: each word → "word"* (quoted), abbreviations → ("st"* OR "street"*), joined by AND. Null when no words. */
  fun match(q: ParsedQuery, abbreviations: Map<String, String>): String?
}
```

- [ ] **Step 1: Write the failing tests.**
  - `lowercasesAndStripsDiacritics`: "Café Señor" → `[cafe, senor]`.
  - `numbersSeparated`: "123 Peachtree St" → numbers `[123]`, words `[peachtree, st]`.
  - `abbreviationExpands`: `("st"* OR "street"*)`.
  - `ftsOperatorsAreEscaped`: the inputs `NEAR(a b)`, `a AND -b`, `"quoted"`, `*`, `(`, `a:b`, `^x` all produce a MATCH string that FTS5 accepts. Run each against an in-memory `PackDb.createForTest` with `search.sql` and expect no exception.
  - `emptyGivesNull`.
- [ ] **Step 2: Run** `$G :core:test --tests '*SearchQueryTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Quote every term, doubling `"` inside it, so operators become plain text.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: safe FTS5 query building".

### Task 22: Local search with ranking (core)

**Files:**
- Create: `core/search/LocalSearch.kt`
- Test: `core/search/LocalSearchTest.kt` (it builds a DB from `search.sql` with about 40 hand-written rows: Atlanta place, Decatur place, "Piedmont Hospital" poi, "123 Peachtree St NE" addresses in Atlanta and in Savannah, "Peachtree Street" streets, and "Hartsfield-Jackson Atlanta International Airport")

**Interfaces:**
- Consumes: `PackDb`, `SearchQuery`, the existing `SearchResult(name, detail, at)`.
- Produces: `class LocalSearch(private val dbs: () -> List<PackDb>) { fun search(raw: String, near: LatLng?, limit: Int = 10): List<SearchResult> }`, with the constants `KIND_WEIGHT = mapOf("place" to -2.0, "poi" to -1.0, "address" to -0.5, "street" to 0.0)` and `DISTANCE_WEIGHT = 0.8`. The score is `bm25(entries_fts, 10, 4, 2, 3) + KIND_WEIGHT + DISTANCE_WEIGHT * ln(1 + km)`, lower is better, over the top 200 candidates. The detail line is "{housenumber} {street}, {city}" for addresses, "{category}, {city}" otherwise, and the city alone for places.

- [ ] **Step 1: Write the failing tests.**
  - `findsPoiByName`: "piedmont hosp" gives Piedmont Hospital first.
  - `nearerWinsForSameName`: "123 peachtree st" near Atlanta gives the Atlanta address first; near Savannah, the Savannah one.
  - `houseNumberFilters`: "125 peachtree" doesn't return 123.
  - `abbreviationMatchesLongForm`: "peachtree street" finds "Peachtree St NE".
  - `placeOutranksStreetForCityName`.
  - `searchesAllPacks`: two DBs, results merged.
  - `noResultsIsEmpty`.
  - `detailFormats`.
- [ ] **Step 2: Run** `$G :core:test --tests '*LocalSearchTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Read abbreviations once per DB.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: on-device search with distance ranking".

### Task 23: Search screen uses local search

**Files:**
- Modify: `app/ui/search/SearchViewModel.kt`, `app/ui/search/SearchScreen.kt`, `strings.xml`, `app/AppGraph.kt` (`localSearch` over `registry.packs.map { PackDb.open(it.file("search")) }`, cached per version)
- Test: `app/.../ui/search/SearchScreenTest.kt` (add cases)

- [ ] **Step 1: Write the failing tests.**
  - `withPackSearchIsLocal`: MockWebServer records 0 requests, and results show.
  - `noteSaysStaysOnPhone`: "Searches stay on this phone."
  - `noLocalResultOffersServer`: with a full server saved, a row "Search {server} instead"; tapping it sends exactly one request with only `q`, `limit` and `lang`.
  - `noPackUsesServerAsV1`.
  - `hubOnlyNeverSearched`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*SearchScreenTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Local search runs on `Dispatchers.IO` with a 150 ms debounce, as the existing typing debounce does.
- [ ] **Step 4: Run.** Expected: PASS. Then run the phase gate: `$G :core:test :app:testDebugUnitTest`.
- [ ] **Step 5: Commit** with the message "search: on-device by default".

---

## Phase P4: pack pipeline

Merge gate: `python -m privatenav_setup.pack build --definition fixture --tiles-stub` produces a complete signed-ready pack here. CI builds it on push. The Georgia workflow is ready but only drafts releases.

### Task 24: Pack definitions and CLI skeleton

**Files:**
- Create: `bundle/builder/privatenav_setup/pack/__init__.py`, `pack/__main__.py`, `pack/definitions.py`, `pack/definitions/georgia.toml`, `bundle/tests/fixtures/pack-fixture.toml`
- Modify: `bundle/builder/pyproject.toml` (add `shapely` and `pmtiles`, pinned to the versions in tests/requirements; `packages = ["privatenav_setup", "privatenav_setup.pack"]`; package data `definitions/*.toml`)
- Test: `bundle/tests/test_pack_cli.py`

**Interfaces:**
- Produces:

```python
@dataclass
class PackDef:
    id: str; name: str; states: list[str]; neighbors: list[str]; buffer_km: float = 25.0
    camera_alerts: bool = False; extract: Path | None = None   # fixture: local .osm/.pbf, no download
def load(name_or_path: str) -> PackDef
# CLI: python -m privatenav_setup.pack build --definition <name|path> --out <dir> [--work <dir>] [--tiles-stub] [--version YYYY-MM-DD]
```

- `georgia.toml`: `id="georgia"`, `name="Georgia"`, `states=["georgia"]`, `neighbors=["alabama","florida","tennessee","north-carolina","south-carolina"]`, `buffer_km=25`, `camera_alerts=true`.

- [ ] **Step 1: Write the failing tests.**
  - `test_load_georgia`.
  - `test_unknown_state_rejected`: a state outside `states.py`.
  - `test_fixture_def_points_at_sample`.
  - `test_cli_help_lists_build`.
- [ ] **Step 2: Run** `$PY test_pack_cli.py`. Expected: FAIL.
- [ ] **Step 3: Implement.** The `build` subcommand calls the stages from Tasks 25-34 in order. Unwired stages raise `NotImplementedError` until their task.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: definitions and CLI".

### Task 25: Extract: buffered area, merge and cut

**Files:**
- Create: `pack/extract.py`
- Test: `bundle/tests/test_pack_extract.py`

**Interfaces:**
- Produces:

```python
def buffered_area(poly_text: str, km: float) -> dict          # GeoJSON MultiPolygon, rounded via poly.coverage_geojson
def write_poly(area: dict, path: Path) -> None                # osmium .poly format
def download_sources(pdef: PackDef, dest: Path) -> list[Path] # Geofabrik us/<state>-latest.osm.pbf + .md5 + .poly (states[0]); MD5 checked; skipped when pdef.extract
def merge_and_cut(pbfs: list[Path], poly: Path, out: Path) -> Path  # osmium merge | osmium extract -p poly --strategy complete_ways --set-bounds
```

- [ ] **Step 1: Write the failing tests.**
  - `test_buffer_grows_area`: the area of `sample.poly` buffered by 25 km is greater than the original, and every original vertex is inside.
  - `test_buffer_km_is_km_not_degrees`: for a square at 33° N, a 1 km buffer gives ≈ +1 km in both x and y, within 5 %.
  - `test_poly_round_trip`: `write_poly`, then `parse_poly`.
  - `test_merge_and_cut_fixture`: skipped with a message if `osmium` (osmium-tool) isn't on PATH. It runs on `sample_pbf` with its own buffered poly, and the output keeps ways 100-102.
  - `test_download_urls`: no network; uses a monkeypatched `_fetch` that records calls.
- [ ] **Step 2: Run** `$PY test_pack_extract.py`. Expected: FAIL.
- [ ] **Step 3: Implement.** Buffer in a local equirectangular projection centered on the polygon's centroid, using shapely `buffer(km*1000, join_style="round")`, then project back. In this container, try `apt-get install -y osmium-tool`; if it fails, the merge test stays skipped here and runs in CI (Task 35).
- [ ] **Step 4: Run.** Expected: PASS (merge test may be skipped).
- [ ] **Step 5: Commit** with the message "pack: buffered extract".

### Task 26: Stable segment keys (pipeline and full bundle)

**Files:**
- Modify: `bundle/builder/privatenav_setup/segment_index.py` (`segment_key`, `assign_keys`, a `key` column in `write_csv`, a `"k"` field in `write_tiles`), `bundle/tests/test_routing_index.py` (update the header assertion)
- Test: `bundle/tests/test_segment_key.py`

**Interfaces:**
- Produces:

```python
def segment_key(way_id: int, shape: list[Point]) -> str   # §7.2 formula; Point = (lon, lat)
def assign_keys(segments: list[Segment]) -> None           # sets Segment.key; duplicates get "|n" by edge_id order, re-hashed
# Segment dataclass gains: key: str = ""
# segments.csv header: "way_id,index,edge_id,road_class,tile_x,tile_y,key"
```

- [ ] **Step 1: Write the failing tests.**
  - `test_vectors`: every case in `packs/schema/segment-key-vectors.json`.
  - `test_keys_unique_on_fixture`.
  - `test_csv_has_key_column`.
  - `test_tile_items_have_k`.
  - `test_keys_stable_across_rebuild`: build routing twice into two dirs; the key sets are equal.
- [ ] **Step 2: Run** `$PY test_segment_key.py test_routing_index.py`. Expected: FAIL.
- [ ] **Step 3: Implement.** Call `assign_keys` inside `build_segments` before returning.
- [ ] **Step 4: Run.** Expected: PASS. Then run `$PY test_traffic_e2e.py`, which must still pass because the hub reads the old columns by name (Task 38 adds key).
- [ ] **Step 5: Commit** with the message "segments: stable keys across builds".

### Task 27: data.sqlite builder

**Files:**
- Create: `pack/data_db.py`
- Test: `bundle/tests/test_pack_data_db.py`

**Interfaces:**
- Produces: `def write_data_db(segments: list[Segment], places: list[Place], path: Path, version: str) -> None`. It uses the DDL from `packs/schema/data.sql`, read from the repo path at build time and shipped as package data with a copy test. Each segment goes into `segment_tiles` for every tile its shape touches, the same rule as `write_tiles`. Places use `places._item` fields plus `tile_x` and `tile_y`. It finishes with `VACUUM`.

- [ ] **Step 1: Write the failing tests.**
  - `test_segments_by_tile_match_segment_tiles`: for every tile, the key set equals the set of `k` in `write_tiles` output.
  - `test_places_round_trip`: fixture `places.osm`.
  - `test_schema_is_shared_file`: the `sqlite_master` SQL equals that from `data.sql`.
- [ ] **Step 2: Run** `$PY test_pack_data_db.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: data.sqlite with segments and places".

### Task 28: Search rows from OSM

**Files:**
- Create: `pack/search_index.py` (row collection part), `bundle/tests/fixtures/search.osm` (about 30 objects: three place nodes with population, an admin_level 8 boundary relation around one of them, named POIs of each tag family, address nodes, a building with an address, named highway ways split across two pieces, and an unnamed highway)
- Test: `bundle/tests/test_pack_search_rows.py`

**Interfaces:**
- Produces:

```python
@dataclass
class Row: name: str; housenumber: str | None; street: str | None; city: str | None; kind: str; category: str | None; lat: float; lon: float; weight: float
CATEGORIES: dict[tuple[str, str], str]   # ("amenity","restaurant") → "Restaurant", ... ; unknown value → title-cased value
def collect_rows(pbf: Path) -> list[Row]
def assign_cities(rows: list[Row], pbf: Path) -> None   # addr:city, else smallest admin_level=8 containing, else nearest place within 15 km
```

- [ ] **Step 1: Write the failing tests.**
  - `test_places_have_weight_by_type_and_population`.
  - `test_poi_category`.
  - `test_building_address_at_centroid`.
  - `test_street_one_row_per_name_and_city`.
  - `test_unnamed_ignored`.
  - `test_city_from_boundary`.
  - `test_city_fallback_nearest_place`.
  - `test_city_none_beyond_15km`.
- [ ] **Step 2: Run** `$PY test_pack_search_rows.py`. Expected: FAIL.
- [ ] **Step 3: Implement.** Use pyosmium `FileProcessor(...).with_areas()` for building and boundary areas, and shapely `STRtree` for boundaries.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: search rows from OSM".

### Task 29: search.sqlite with FTS and abbreviations

**Files:**
- Modify: `pack/search_index.py` (writer part)
- Test: `bundle/tests/test_pack_search_db.py`

**Interfaces:**
- Produces:
  - `ABBREVIATIONS: dict[str, str]` holds at least: st street, rd road, ave avenue, blvd boulevard, dr drive, ln lane, hwy highway, pkwy parkway, ct court, pl place, sq square, cir circle, n north, s south, e east, w west, ne northeast, nw northwest, se southeast, sw southwest, mt mount, ft fort, i interstate, us us.
  - `def alt_forms(text: str) -> str`: the expanded and contracted variants, space-joined.
  - `def write_search_db(rows: list[Row], path: Path, version: str) -> None`: DDL from `search.sql`, fills `abbreviations`, `INSERT INTO entries_fts(entries_fts) VALUES('rebuild')`, `optimize`, `VACUUM`.

- [ ] **Step 1: Write the failing tests.**
  - `test_alt_forms`: "Peachtree St NE" contains "peachtree street northeast".
  - `test_prefix_query_finds_poi`: `entries_fts MATCH '"piedm"*'` finds the hospital.
  - `test_abbreviations_table_filled`.
  - `test_db_opens_in_kotlin_reader_schema`: the table list equals that of `search.sql`.
- [ ] **Step 2: Run** `$PY test_pack_search_db.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: search.sqlite builder".

### Task 30: Tiles and style

**Files:**
- Create: `pack/tiles.py`, `pack/style.py`
- Modify: `bundle/tiles/build.sh` (accept `POLYGON` and `OUTPUT` env vars; existing defaults unchanged)
- Test: `bundle/tests/test_pack_tiles_style.py`

**Interfaces:**
- Produces:

```python
def build_tiles(pbf: Path, area_poly: Path, out: Path, *, stub: bool, heap: str = "3g", planetiler_cmd: list[str] | None = None) -> None
    # stub: pmtiles v3 with one z0 tile containing an MVT with an empty "earth" layer (mapbox_vector_tile not needed: write a fixed 
    # minimal MVT byte string constant); real: planetiler_cmd or ["java", f"-Xmx{heap}", "-jar", <basemaps jar>, f"--osm_path={pbf}",
    # f"--polygon={area_poly}", "--download", f"--output={out}"]
def write_style(template: Path, assets_zip: Path, out_dir: Path) -> None
    # style.json with placeholders pmtiles://{tiles}, "{glyphs}/{fontstack}/{range}.pbf", "{sprite}"; fonts only ranges
    # 0-255 … 768-1023 and 8192-8447 for each fontstack the template uses; sprites as in www.extract_assets; tar → out_dir/style.tar
```

- [ ] **Step 1: Write the failing tests.**
  - `test_stub_pmtiles_header`: the magic `PMTiles` and version 3, read back with the `pmtiles` reader.
  - `test_real_command_line`: a recorded command for a fake `planetiler_cmd` that writes a file.
  - `test_style_has_only_placeholders`: no `http` in `style.json`.
  - `test_font_subset_ranges`.
  - `test_style_tar_safe_names`.
- [ ] **Step 2: Run** `$PY test_pack_tiles_style.py`. Expected: FAIL.
- [ ] **Step 3: Implement.** Reuse `www.extract_assets` and the pinned tree hash. In tests, the assets zip is a small zip built from `/tmp/claude-0/.../basemaps-assets` if present, else a generated mini zip with one font range and one sprite.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: tiles and local style".

### Task 31: Traffic probe pair

**Files:**
- Create: `pack/probe.py`
- Test: `bundle/tests/test_pack_probe.py`

**Interfaces:**
- Produces: `def pick_probe(config: Path, segments: list[Segment], seed: int = 0) -> dict | None`. The result is `{"from":[lat,lon],"to":[lat,lon],"segments":[keys]}`.
  - Candidates are segments of class primary or secondary (on the fixture, any class) whose way runs 1-3 km (fixture: any length > 50 m).
  - For each candidate, route from the way start to its end with pyvalhalla `Actor.route`.
  - Accept when every edge of the route is in the way's keys, and when, with those edges at 5 km/h, the route has no alternative within 1.5× its time. Check this by routing with `exclude_polygons` around the way; if that has no route or is slower than 1.5× the base route, accept.
  - Return None when nothing qualifies (the app then uses "reopen" mode, §7.4).

- [ ] **Step 1: Write the failing tests.**
  - `test_probe_on_fixture`: a probe whose segments are keys of way 100 or 102.
  - `test_probe_none_when_no_candidates`: an empty list gives None.
  - `test_probe_deterministic_with_seed`.
- [ ] **Step 2: Run** `$PY test_pack_probe.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: traffic probe pair".

### Task 32: Package, manifest and catalog

**Files:**
- Create: `pack/package.py`, `pack/catalog.py`, `pack/LICENSE-DATA.txt.in` (ODbL attribution, OSM data date, source notice "Built from OpenStreetMap data with the Private Nav pipeline, commit {commit}: {repo URL}")
- Modify: `pack/__main__.py` (wire all stages)
- Test: `bundle/tests/test_pack_build_fixture.py`

**Interfaces:**
- Produces:

```python
def package(work: Path, out: Path, pdef: PackDef, version: str, built_at: str, osm_timestamp: str, commit: str,
            coverage: dict, probe: dict | None) -> Path   # gzip -9 (mtime=0) routing/traffic/admins/search/data/style/hub/license; asset names "<id>-<role-file>"; manifest.json in out; returns manifest path
def update_catalog(catalog: dict | None, manifest: dict, manifest_ref: str, updated: str) -> dict  # replaces entry with same id; sizes from manifest
```

- [ ] **Step 1: Write the failing tests.** `test_pack_build_fixture.py` runs the whole CLI on `pack-fixture.toml` with `--tiles-stub` into a tmp dir (session fixture) and then checks:
  - `test_manifest_valid_against_schema`;
  - `test_every_hash_and_size_matches`: re-hash the files, gunzip and re-hash;
  - `test_assets_under_2gib`;
  - `test_hub_file_not_for_phone`;
  - `test_runtime_key_signature_verifies`: sign with `cryptography` and verify with the same code path as `pack-key.sh verify`, calling `tools/pack-key.sh verify` through subprocess when `openssl` ≥ 3 is present;
  - `test_catalog_update_replaces_entry`;
  - `test_reproducible`: two builds with the same inputs and `--version` give identical sha256 for search, data and style (routing may differ by build timestamps; assert and document whichever holds);
  - `test_license_file_present`.
- [ ] **Step 2: Run** `$PY test_pack_build_fixture.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS. Also run the whole bundle suite, `$PY`. Expected: PASS.
- [ ] **Step 5: Commit** with the message "pack: package, manifest and catalog".

### Task 33: Signing key tool (owner-run) and release tools

**Files:**
- Create: `tools/pack-key.sh`, `tools/update-catalog.sh`, `tools/check-pack-release.sh`, `tools/make-pnpack.sh`, `tools/mirror-packs.sh`, `tools/README.md` (the owner's steps from spec §9, word for word)
- Test: `bundle/tests/test_pack_tools.py` (shellcheck plus behavior)

**Interfaces:**
- `pack-key.sh new <keydir>`: refuses when `<keydir>` is inside the git work tree (`git rev-parse --show-toplevel` prefix check). It runs `openssl genpkey -algorithm ed25519 -aes-256-cbc`, which prompts for the passphrase, and writes `<keydir>/pack-signing-key.pem` (0600) and `<keydir>/pack-signing-key.pub.json` `{"key_id":"pn-<yyyy><letter>","public_key":"<b64>"}`. It prints the `PackKeys.kt` line and the hub `public_keys` line.
- `pack-key.sh sign <keydir> <file>`: `openssl pkeyutl -sign -rawin`, writes `<file>.sig` as §7.2 JSON.
- `pack-key.sh verify <pub.json> <file>`: exit 0 or 1.
- `update-catalog.sh <tag> [--catalog <path>] [--app-snapshot]`: reads the draft release manifest with `gh release download`, then calls `python -m privatenav_setup.pack catalog-update`. `--app-snapshot` also writes `android/app/src/main/assets/packs-catalog.json`.
- `check-pack-release.sh <tag>`: downloads all assets and re-hashes them against the manifest.
- `make-pnpack.sh <manifest-url> <out.pnpack>`: downloads with curl and builds the tar in §7.2 order.
- `mirror-packs.sh <catalog-url> <dest-dir>`: copies the catalog, signatures and every phone file, keeping relative paths, and verifies the hashes.

- [ ] **Step 1: Write the failing tests.**
  - `test_shellcheck_all_tools`.
  - `test_new_refuses_inside_repo`.
  - `test_sign_and_verify_round_trip`: `new` in a tmp dir with the passphrase from `PN_KEY_PASS` (an env var that is documented as being for tests only; interactive is the default).
  - `test_verify_rejects_tampered`.
  - `test_make_pnpack_order`: against a local `python -m http.server` serving the fixture pack.
  - `test_mirror_copies_and_verifies`.
  - `test_no_private_key_in_repo`: `git ls-files` has no `*.pem` and no `-----BEGIN PRIVATE KEY` in any tracked file.
- [ ] **Step 2: Run** `$PY test_pack_tools.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "tools: offline pack signing and release helpers".

### Task 34: Packs workflow

**Files:**
- Create: `.github/workflows/packs.yml`
- Test: `bundle/tests/test_pack_workflow.py`

The workflow has three jobs:
- **`fixture`** runs on push and pull_request touching `bundle/builder/**`, `packs/**`, `tools/pack-*` or the workflow file. It does setup-python 3.12, apt `osmium-tool`, pip, then `pytest bundle/tests/test_pack_*.py test_segment_key.py`, then builds the fixture pack with `--tiles-stub` and uploads it as an artifact.
- **`fixture-real-tiles`** runs weekly at `23 4 * * 1` and on dispatch. It uses Java 21, builds the basemaps jar from `bundle/tiles` (the same pinned commit), caches the Planetiler sources with `actions/cache`, then builds the fixture without the stub and checks the pmtiles has more than one tile.
- **`build`** runs at `17 3 2 * *` and on `workflow_dispatch` (input `definition`, default `georgia`). It has `permissions: contents: write`. It frees disk (remove `/usr/share/dotnet`, `/opt/ghc`, `/usr/local/lib/android`), builds the pack, and runs `gh release create pack-<id>-<version> --draft --title ... --notes-file <notes> dist/*`. The notes are generated with sizes, OSM date and the "Owner: sign manifest.json and publish (tools/README.md)" checklist. It never signs and never publishes.

Every `uses:` is pinned to a full commit SHA, with the tag in a comment (v1 deferral "build 17").

- [ ] **Step 1: Write the failing tests.**
  - `test_actionlint`: download `actionlint` pinned by checksum into the venv, or skip with a reason if unreachable.
  - `test_build_job_only_drafts`: parse the YAML; the `gh release create` line has `--draft`, and there is no `gh release edit --draft=false` and no `publish`.
  - `test_actions_pinned_by_sha`.
  - `test_no_secrets_used_except_github_token`.
- [ ] **Step 2: Run** `$PY test_pack_workflow.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "ci: pack pipeline workflow (draft releases only)".

### Task 35: Cross-language check on the pipeline's fixture pack

**Files:**
- Modify: `android/core/build.gradle.kts` (if the property `fixturePack` is set, pass it to tests as a system property), `android/tools/make-fixture-pack.sh` (now calls the pack CLI with `--tiles-stub` and signs with a runtime key), the regenerated `android/app/src/androidTest/assets/fixture-pack/*`
- Create: `core/pack/PipelineFixtureTest.kt` (skipped via `Assume` when the property is absent), `bundle/tests/test_pack_kotlin_reads.py` (builds the fixture and runs `$G :core:test --tests '*PipelineFixtureTest' -PfixturePack=<dir>`; skipped if Java/Gradle are unavailable)

- [ ] **Step 1: Write `PipelineFixtureTest`.**
  - `installsPipelinePack`: `importTar` of a `.pnpack` made by `make-pnpack.sh` from a local http.server, trusting the runtime key.
  - `localSearchFindsFixturePoi`.
  - `packDataSegmentsMatchKeys`: every key in `data.sqlite` recomputes with `SegmentKey`. This test is written in Task 37; until then, mark it `@Ignore("enable in Task 37")`.
  - `styleBuildsWithoutHttp`.
- [ ] **Step 2: Run** `$PY test_pack_kotlin_reads.py`. Expected: PASS for the enabled tests.
- [ ] **Step 3:** Run `android/tools/make-fixture-pack.sh`, then `$G :app:compileDebugAndroidTestKotlin`. Expected: success. Then run the phase gate: `$PY` (all) and `$G :core:test`.
- [ ] **Step 4: Commit** with the message "test: Kotlin reads the pipeline's fixture pack".

---

## Phase P5: local segments and places, hub slimming, speeds, live traffic

Merge gate: in a pack, speed sharing, traffic colors, places and cameras come from the pack, and speeds go out as keys. The hub accepts keys, can run hub-only, and refreshes segment lists from the catalog. Live speeds reach local routes in whatever mode the probe found.

### Task 36: Segment key in the app and the new speed wire format (core)

**Files:**
- Create: `core/speeds/SegmentKey.kt`
- Modify: `core/hub/HubModels.kt`, `core/speeds/SegmentTiles.kt` (`SegmentTile.Entry` gains `k: String? = null`; `Segment` gains `key: String?`), `core/speeds/SpeedUploadQueue.kt`, `core/speeds/Traffic.kt`
- Test: `core/speeds/SegmentKeyTest.kt` (vectors file), `core/hub/HubClientTest.kt`, `core/speeds/TrafficTest.kt`, `core/speeds/SpeedUploadQueueTest.kt` (add cases)

**Interfaces:**
- Produces:

```kotlin
object SegmentKey { fun of(wayId: Long, shape: List<LatLng>): String }
@Serializable data class SpeedItem(val segment: String, @SerialName("speed_kmh") val speedKmh: Double)   // replaces way_id/index
@Serializable data class TileSpeed(val segment: String? = null, @SerialName("way_id") val wayId: Long? = null, val index: Int? = null, @SerialName("speed_kmh") val speedKmh: Int)
// trafficLines(segments, speeds) matches by key when both have one, else by (wayId,index)
```

- `SegmentKey` hashes integer microdegrees (packs/README.md, amended in P4 fix round 1): each coordinate is `Math.round(v * 1e6)`, written `BigDecimal.valueOf(n, 6).toPlainString()`. Check each vector's `text` field before the hash.
- The queue sends nothing for a segment without a key, which can only happen against an old full server whose tiles lack `k`.

- [ ] **Step 1: Write the failing tests.**
  - `SegmentKeyTest.vectors`.
  - `HubClientTest.submitSpeedSendsSegmentKeyOnly`: the body is exactly `{"segment":"…","speed_kmh":…}`.
  - `TrafficTest.matchesByKey`.
  - `TrafficTest.fallsBackToWayIndexForOldServers`.
  - `SpeedUploadQueueTest.segmentWithoutKeyIsNotSent`.
- [ ] **Step 2: Run** `$G :core:test --tests '*SegmentKeyTest' --tests '*HubClientTest' --tests '*TrafficTest' --tests '*SpeedUploadQueueTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Use the microdegree rule in the note above. Each coordinate becomes `n = Math.round(v * 1e6)`, the polyline6 integer, and is written from that integer with exactly 6 decimals as `BigDecimal.valueOf(n, 6).toPlainString()` (`33.750055`, `-0.000001`, `0.000000`). Never format a double. Check each vector's `text`. Shapes come only from polyline6 decoding (packs/README.md).
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "speeds: stable segment keys on the wire".

### Task 37: Pack data reader and local segments and places

**Files:**
- Create: `core/pack/PackData.kt`
- Modify: `app/AppGraph.kt` (`trafficFor` and `placesFor` read local `PackData` when `packs.packAt(tile center)` is non-null, else the v1 server path; the segment matcher's tile source too), `core/pack/PipelineFixtureTest.kt` (remove the `@Ignore`)
- Test: `core/pack/PackDataTest.kt`, `app/.../AppFlowTest.kt` (add cases)

**Interfaces:**
- Produces:

```kotlin
class PackData(private val db: PackDb) {
  fun segmentsInTile(tile: Tile12): List<Segment>   // via segment_tiles join; Segment.key set
  fun segment(key: String): PackSegment?            // + edgeId for the traffic writer
  fun placesInTile(tile: Tile12): List<Poi>
}
data class PackSegment(val segment: Segment, val edgeId: Long)
```

- [ ] **Step 1: Write the failing tests.**
  - `segmentsInTileDecodesShapes`.
  - `segmentByKey`.
  - `placesInTileMatchPoiParser`: the same `Poi` values as `parsePoiTile` on equivalent JSON.
  - `AppFlowTest.insidePackNoSegmentOrPlaceRequests`: MockWebServer gets only hub `/v1/reports` and `/v1/speeds` calls.
  - `AppFlowTest.outsidePackUsesServerTiles`.
  - `AppFlowTest.cameraAlertsOfferedByPackFeature`: inside a pack with `features.camera_alerts = true` the Camera alerts setting is enabled (still off by default); with `false` it shows "{pack} doesn't offer camera alerts in its area." (v1.1 string with the pack name).
- [ ] **Step 2: Run** `$G :core:test --tests '*PackDataTest'` and `$G :app:testDebugUnitTest --tests '*AppFlowTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS. Also run `$PY test_pack_kotlin_reads.py`. Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: segments, places and cameras from the pack".

### Task 38: Hub segment index with keys, multiple files and both item forms

**Files:**
- Modify: `hub/src/traffic/mod.rs` (`SegmentIndex::load_many(paths)`, keyed by `SegmentKey(u64)` parsed from 16 hex, with a legacy map `(way_id, index) → key` only for the bundle's own file), `hub/src/speeds.rs` (store keyed by `SegmentKey`), `hub/src/api/speeds.rs` (`SpeedItem` is an untagged enum `Key { segment, speed_kmh } | Legacy { way_id, index, speed_kmh }`; the list output is as §7.1), `hub/src/traffic/writer.rs` (look up edges by key)
- Test: unit tests in those files, plus `hub/tests/api_speeds.rs` if the crate has integration tests, otherwise the existing `api/mod.rs` test module

- [ ] **Step 1: Write the failing tests.**
  - `key_item_accepted_and_capped_by_class`.
  - `legacy_item_accepted_with_bundle_index`.
  - `legacy_item_rejected_without_legacy_map`.
  - `unknown_key_rejected_400`.
  - `bad_hex_rejected_400`.
  - `union_of_two_versions_merges_same_key`: three reports split across versions publish.
  - `list_returns_segment_and_legacy_fields`.
  - `csv_without_key_column_still_loads_legacy`, for old bundle builds: such rows have no key and are legacy-only (documented in hub/README.md).
- [ ] **Step 2: Run** `$CARGO`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** `$CARGO` and `$PY test_traffic_e2e.py`. Expected: PASS.
- [ ] **Step 5: Commit** with the message "hub: stable segment keys, multi-version index".

### Task 39: Hub catalog refresh for segment lists

**Files:**
- Create: `hub/src/packs.rs`
- Modify: `hub/src/config.rs` (`[packs]`: `catalog: String`, `public_keys: Vec<{key_id, public_key}>`, `ids: Vec<String>`, `refresh_hours: u64 = 24`, `keep: usize = 2`, `dir: String`), `hub/Cargo.toml` (`ed25519-dalek` latest stable, `base64`, `sha2`, `flate2` if not present), `hub/src/main.rs` (spawn the refresh task; swap the index atomically with `ArcSwap` or `RwLock`, whichever `traffic/mod.rs` already uses), `hub/hub.example.toml`
- Test: unit tests in `packs.rs` against a local `axum` file server in the test

- [ ] **Step 1: Write the failing tests.**
  - `refresh_loads_newest_keep_versions`.
  - `bad_catalog_signature_keeps_current_index`.
  - `manifest_hash_mismatch_keeps_current_index`.
  - `catalog_older_than_seen_ignored`.
  - `unreachable_catalog_retries_next_interval_and_logs_no_url_query`.
  - `files_written_only_under_dir`.
- [ ] **Step 2: Run** `$CARGO packs`. Expected: FAIL.
- [ ] **Step 3: Implement.** It uses the existing HTTP client crate from `feeds/`. The status page shows "Segment lists: georgia 2027-01-02, 2026-12-02 (refreshed {time})".
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "hub: refresh segment lists from the signed pack catalog".

### Task 40: Server info for hub-only servers (hub + app)

**Files:**
- Modify: `hub/src/config.rs` (`Services.routing/tiles/search: Option<String>`, `packs: Option<String>`), `hub/src/api/info.rs` (publish only what's set; `features.speeds = true`, `features.reports = true`), `core/server/ServerInfo.kt` (nullable `routing`, `tiles`, `search`; `packs: String? = null`; `Features.speeds/reports = false` defaults; `Server.isFull`, `Server.isHub = true`), `core/server/Discovery.kt` (host rule applies to `packs` too), `core/server/ServerRegistry.kt` (`fullServerFor`, `hubFor`), `app/AppGraph.kt` (`serving` uses full servers only; `hubFor` any), `core/server/CommunityList.kt` (`kind`, default `"full"`)
- Test: `hub` info tests, `core/server/ServerInfoTest.kt`, `DiscoveryTest.kt`, `ServerRegistryTest.kt`, `CommunityListTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - hub `info_hub_only_omits_services`.
  - `ServerInfoTest.hubOnlyParses`.
  - `ServerInfoTest.v1InfoIsFull`.
  - `DiscoveryTest.packsOnOtherHostRefused`.
  - `ServerRegistryTest.hubOnlyNeverServing`.
  - `CommunityListTest.kindDefaultsFull`.
- [ ] **Step 2: Run** `$CARGO info` and `$G :core:test --tests 'org.privatenav.core.server.*'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Also update `chooseRoute` from Task 18 to use `isFull`.
- [ ] **Step 4: Run.** Expected: PASS, plus `$G :app:testDebugUnitTest`.
- [ ] **Step 5: Commit** with the message "hub-only servers: optional map services".

### Task 41: Hub-only bundle and full-bundle pack mirror

**Files:**
- Create: `bundle/hub-only/docker-compose.yml` (caddy + hub, the same hardening as the full bundle: `read_only`, `cap_drop`, `no-new-privileges`, log rotation, mem_limit 256m for the hub), `bundle/hub-only/Caddyfile` (logs off; `/packs/*` static when mirrored), `bundle/hub-only/hub-only.example.toml` (name, domain, pack id, optional `mirror = false`), `bundle/hub-only/setup.sh`, `bundle/hub-only/README.md`
- Modify: `bundle/private-nav.example.toml` and `config.py` (`pack_mirror = false`), `bundle/setup.sh` (runs `tools/mirror-packs.sh` when the option is on), `bundle/builder/privatenav_setup/generate.py` (`services.packs` and the `[packs]` block in the generated hub.toml)
- Test: `bundle/tests/test_hub_only.py`, plus additions to `test_compose.py` and `test_config.py`

`setup.sh` (hub-only):
1. Reads the config.
2. Fetches the default catalog and its manifest, and verifies both with `tools/pack-key.sh verify` against the public key in `bundle/hub-only/pack-public-key.json`, which is a placeholder until the owner's key exists (§9).
3. Writes `data/hub/hub.toml` with the coverage from the manifest and the `[packs]` block.
4. Optionally mirrors.

- [ ] **Step 1: Write the failing tests.**
  - `test_compose_has_only_caddy_and_hub`.
  - `test_hardening_matches_full_bundle`.
  - `test_setup_writes_hub_toml_from_fixture_catalog`: local http.server and a runtime key written to a tmp public-key file via the `PN_PACK_PUBKEY` override, which is documented as being for tests.
  - `test_setup_refuses_unverified_catalog`.
  - `test_full_bundle_mirror_option`.
  - `shellcheck`.
- [ ] **Step 2: Run** `$PY test_hub_only.py test_compose.py test_config.py`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "bundle: hub-only server and optional pack mirror".

### Task 42: Traffic file writer port (core)

**Files:**
- Create: `core/traffic/TrafficTar.kt`, `bundle/tests/test_traffic_golden.py` (writes `android/core/src/test/resources/traffic/golden-*.tar`: a zeroed `traffic.tar` from the fixture build and the same file after the hub's writer set 3 known keys to 20, 45 and 90 km/h, using `hub --write-test-speeds` from `hub/examples/`, a new example program)
- Create: `hub/examples/write_test_speeds.rs`
- Test: `core/traffic/TrafficTarTest.kt`

**Interfaces:**
- Produces:

```kotlin
class TrafficTar(private val file: File) : Closeable {   // RandomAccessFile "rw"; parses index.bin like hub/src/traffic/file.rs
  fun write(edgeId: Long, speedKmh: Int?)                 // null → zero; encodes exactly as hub encode_speed
  fun zeroAll()
  fun flush()                                             // FileChannel.force(false)
}
```

- [ ] **Step 1: Write the failing tests.**
  - `parsesIndex`.
  - `writesMatchGoldenBytes`: start from the zeroed golden, write the 3 speeds, and the bytes equal `golden-speeds.tar`.
  - `zeroAllMatchesZeroedGolden`.
  - `unknownEdgeIgnored`.
  - `neverChangesFileLength`.
- [ ] **Step 2: Run** `$PY test_traffic_golden.py`, then `$G :core:test --tests '*TrafficTarTest'`. Expected: Python PASS (it writes the goldens) and Kotlin FAIL.
- [ ] **Step 3: Implement.** Port `file.rs` line by line; cite it in the KDoc.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "core: traffic.tar writer ported from the hub".

### Task 43: Live traffic on the phone

**Files:**
- Create: `core/traffic/LiveTraffic.kt`
- Modify: `app/AppGraph.kt` (a working copy at `noBackupFilesDir/traffic/<id>-<version>.tar`, copied from `pack.trafficPristine` at app start and at install; after each `speedsInTile` fetch, `liveTraffic.update(...)`; with no hub configured, zero and stop)
- Test: `core/traffic/LiveTrafficTest.kt`

**Interfaces:**
- Produces:

```kotlin
class LiveTraffic(private val tar: () -> TrafficTar?, private val edgeFor: (key: String) -> Long?, private val nowMs: () -> Long) {
  fun update(speeds: List<TileSpeed>)   // keys only; remembers fetchedAt
  fun expire()                          // zero entries older than 15 min (EXPIRY_MS = 900_000)
  fun clear()
  val changedSinceMs: Long              // for the reopen mode
}
```

- [ ] **Step 1: Write the failing tests.**
  - `writesKnownKeys`.
  - `ignoresUnknownKeys`.
  - `expiresAfter15Minutes`.
  - `clearZeroesAll`.
  - `noTarIsNoop`.
- [ ] **Step 2: Run** `$G :core:test --tests '*LiveTrafficTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: live hub speeds in on-device routes".

### Task 44: Traffic probe and modes

**Files:**
- Create: `app/traffic/TrafficProbe.kt`
- Modify: `app/routing/LocalRouteProvider.kt` (in `reopen` mode, call `engines.reopen(pack)` before a route if `liveTraffic.changedSinceMs` is more than 2 min after the last reopen), `app/packs/PackManager.checkAndConfirm` (route the probe once as an install check, with no traffic writes), `app/ui/maps/PackDetailsScreen.kt` (the three §7.4 strings), `core/settings` (the `trafficModes` map from Task 10)
- Test: `app/.../traffic/TrafficProbeTest.kt`

**Interfaces:**
- Produces:

```kotlin
enum class TrafficMode { LIVE, REOPEN, OFF }
class TrafficProbe(private val engines: EngineCache, private val traffic: (InstalledPack) -> TrafficTar, private val edgeFor: (InstalledPack, String) -> Long?) {
  suspend fun run(pack: InstalledPack): TrafficMode   // §7.4 steps 1-5; no probe in manifest → REOPEN; any exception → OFF
}
```

- [ ] **Step 1: Write the failing tests.** The fake engine returns a duration that depends on whether the fake tar has slow speeds, and whether it has been reopened since.
  - `liveWhenSeenImmediately`.
  - `reopenWhenSeenAfterReopen`.
  - `offWhenNeverSeen`.
  - `noProbeMeansReopen`.
  - `probeSegmentsZeroedAfter`.
  - `exceptionMeansOffAndRoutingStillWorks`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*TrafficProbeTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.** The probe runs when the first trip starts with a hub configured and the mode for `id@version` is unknown.
- [ ] **Step 4: Run.** Expected: PASS. Add device check 4 to `android/VERIFY-v2.md` with the exact steps (§12.4).
- [ ] **Step 5: Commit** with the message "app: per-device live traffic probe".

### Task 45: Old hub refusals stop speed items

**Files:**
- Modify: `core/speeds/SpeedUploadQueue.kt` (one `HubException(REJECTED)` for a key item, meaning a 400 from a v1 hub, sets `stoppedForTrip = true`; it resets at `tripStarted()`)
- Test: `core/speeds/SpeedUploadQueueTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - `firstRejectionStopsTrip`: no more submits after it.
  - `newTripResumes`.
  - `rateLimitDoesNotStop`: 429 is a different kind.
- [ ] **Step 2: Run** `$G :core:test --tests '*SpeedUploadQueueTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS. Phase gate: `$G :core:test :app:testDebugUnitTest`, `$CARGO`, `$PY`.
- [ ] **Step 5: Commit** with the message "speeds: stop for the trip when a hub refuses key items".

---

## Phase P6: no-server UX, What We Send, migration, docs

Merge gate: a fresh install reaches a working offline map with no server. What We Send matches §8.2 in every state. Docs and the device checklist are complete.

### Task 46: New first run

**Files:**
- Modify: `app/ui/onboarding/OnboardingScreens.kt`, `OnboardingViewModel.kt`, `strings.xml`; create `android/app/src/main/assets/packs-catalog.json` (the fixture-shaped snapshot: Georgia with estimated sizes, marked `"snapshot": true`), `assets/community.json` (`kind` on each entry)
- Test: `app/.../ui/onboarding/OnboardingTest.kt`

- [ ] **Step 1: Write the failing tests.**
  - `order`: Welcome, Get your map, Allow location, Reports and traffic, Map.
  - `welcomePromiseLine1`: "Maps, search and directions run on this phone."
  - `getYourMapListsSnapshotWithoutNetwork`: 0 requests.
  - `downloadGoesThroughDisclosure`.
  - `importPathAvailable`.
  - `ownServerPathIsV1Flow`.
  - `reportsAndTrafficCopyAndNotNow`: the copy from §7.8, exactly.
  - `finishingWithoutHubLeavesNoServer`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*OnboardingTest'`. Expected: FAIL.
- [ ] **Step 3: Implement** to the mockup.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "onboarding: map first, hub optional".

### Task 47: No hub means no report or traffic controls

**Files:**
- Modify: `app/ui/nav/NavigationScreen.kt`, `app/ui/map/MapScreen.kt`, `app/ui/components/ServerChip.kt`, `app/ui/settings/SettingsScreen.kt`, `app/AppGraph.kt` (`hubConfigured: StateFlow<Boolean>`; `handsFreeKeyTarget` returns null without a hub), `strings.xml`
- Test: `NavigationScreenTest.kt`, `MapScreenTest.kt`, `SettingsTest.kt`, `HandsFreeReportTest.kt` (add cases)

- [ ] **Step 1: Write the failing tests.**
  - `noHubNoReportButtonWhileDriving`.
  - `noHubNoReportButtonOnMap`.
  - `noHubNoTrafficLayer`.
  - `noHubNoShareSpeedsRow`.
  - `noHubSettingsShowsAddAHub`: "Reports and traffic: Add a hub".
  - `noHubHandsFreeKeysIgnored`.
  - `chipShowsPackOnPhone`: "Georgia map, on this phone", with the TalkBack label "Georgia map, on this phone. See what we send."
  - `chipShowsPackAndHub`.
  - `withHubEverythingAsV11`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*NavigationScreenTest' --tests '*MapScreenTest' --tests '*SettingsTest' --tests '*HandsFreeReportTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: reports and traffic only with a hub".

### Task 48: What We Send rewrite

**Files:**
- Modify: `app/ui/settings/WhatWeSendScreen.kt`, `strings.xml` (the §8.2 strings verbatim; the v1 strings kept for rows that still apply), `docs/design/2026-12-14-app-ux-design.md` (full v2 text under section 13)
- Test: `app/.../ui/settings/WhatWeSendTest.kt` (create, or extend `SettingsTest.kt`)

- [ ] **Step 1: Write the failing tests.** One per state, each asserting the exact visible rows:
  - `packNoHub`: intro, download row, search/route/map "Nothing leaves this phone." rows, and Never sent with the new line; no reports, drive or vote rows.
  - `packAndHub`: adds the reports/traffic, drive, vote and "What the hub could see" rows.
  - `packHubAndFullServer`: the route row has the second sentence.
  - `noPackFullServer`: exactly the v1.1 screen.
  - `customSourceNamesHost`.
  - `githubSourceSaysGitHub`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*WhatWeSendTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "What We Send: v2 rows".

### Task 49: Migration card, stale notice and optional auto-check

**Files:**
- Create: `app/packs/UpdateCheckWorker.kt` (periodic 30 days, `UNMETERED` and `requiresBatteryNotLow`, enqueued only while `autoUpdateChecks` is true, cancelled when it turns off; it only reads the catalog and offers an update notification; it never downloads on its own)
- Modify: `app/ui/map/MapScreen.kt`, `MapViewModel.kt`, `app/ui/maps/MapsScreen.kt` (the "Check automatically" switch with the subtitle "Once a month on Wi-Fi. Each check tells {host} your internet address."), `strings.xml`
- Test: `MapViewModelTest.kt`, `MapsScreenTest.kt` (add cases)

- [ ] **Step 1: Write the failing tests.**
  - `migrationCardOnceForV11Users`: servers saved, no pack, `migrationCardShown=false`, with the §10 copy.
  - `migrationCardNotForFreshInstalls`.
  - `staleNoticeAfter60Days`: computed from `manifest.builtAt` and the injected clock; shown once per version.
  - `autoCheckOffByDefaultNoWorkEnqueued`.
  - `autoCheckOnEnqueuesUnmeteredMonthly`.
  - `autoCheckNeedsDisclosedSource`.
- [ ] **Step 2: Run** `$G :app:testDebugUnitTest --tests '*MapViewModelTest' --tests '*MapsScreenTest'`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message "app: migration card, stale notice, optional update checks".

### Task 50: Docs, version, device checklist

**Files:**
- Modify:
  - `core/Version.kt` (`2.0.0`);
  - `android/README.md` (packs, fixture pack, device tests);
  - `bundle/README.md` (segment keys, `pack_mirror`, a link to hub-only, and the "Privacy" section adding that phones with a pack send the server no routes, searches or tiles);
  - `bundle/VERIFY.md` (the key column);
  - `hub/README.md` (`[packs]`, key items);
  - the root `README.md` (offline-first summary);
  - `docs/superpowers/specs/2026-12-14-private-nav-design.md` (the "Non-goals" line on offline maps gets "(done in v2, see the v2 spec)"; the anti-goal amendment is **not** applied, see v2 §8.1);
  - `android/VERIFY-v2.md` (all §12 checks with steps).
- Test: `VersionTest.kt` (update), and `$PY test_setup_sh.py` (the docs-referenced commands still exist)

- [ ] **Step 1:** Update `VersionTest` to expect 2.0.0. Run `$G :core:test --tests '*VersionTest'`. Expected: FAIL, then implement, then PASS.
- [ ] **Step 2:** Write the docs. Check every command they name with `bash -n` or `--help` where runnable.
- [ ] **Step 3:** Full gate:
  - `$G check assembleDebug assembleRelease`;
  - `tools/check-apk.sh` on both universal APKs;
  - `$PY` (all);
  - `$CARGO`.

  Expected: all green.
- [ ] **Step 4: Commit** with the message "docs: v2 offline-first, version 2.0.0".

### Task 51: Whole-branch review and stand-in privacy audit

- [ ] **Step 1:** Request a whole-branch review on the most capable model (owner's build method), using `superpowers:requesting-code-review`, with the spec and this plan as context. Fix the findings with `superpowers:receiving-code-review`.
- [ ] **Step 2:** Stand-in audit against §4 and §8.3. Record one line per rule in `docs/decisions/owner-proxy-log.md`. Explicitly confirm three things:
  - (a) no request in pack mode carries a trip, search or viewport: `AppFlowTest` plus the device netstats check;
  - (b) the pack host is contacted only after disclosure;
  - (c) §8.1 still waits for the real owner.
- [ ] **Step 3:** Push the branch. Do not merge, publish a release, or paste a real key. Those are the real owner's (§14).
- [ ] **Step 4: Commit** the log with the message "decisions: v2 audit".

---

## Phase summary

| Phase | Tasks | Mergeable result |
|---|---|---|
| P1 Pack format, download/verify, local map | 1-13 (13) | Signed packs download or import and draw offline; disclosure before first contact |
| P2 On-device routing | 14-19 (6) | Local routes inside a pack, server fallback, device check |
| P3 On-device search | 20-23 (4) | Local search with distance ranking |
| P4 Pipeline | 24-35 (12) | Fixture pack built here and in CI; Georgia workflow drafts releases; owner tools |
| P5 Segments/places local, hub slimming, speeds, live traffic | 36-45 (10) | Key-based speeds, hub-only bundle, catalog refresh, live speeds in local routes |
| P6 UX and docs | 46-51 (6) | Map-first onboarding, no-hub UI, What We Send, migration, docs, review |

Order: P4 may run before or alongside P2/P3. P1-P3 use `FixturePacks`, and Task 35 joins them. Task 40 makes `Services` fields nullable, and Task 18 adapts to it.
