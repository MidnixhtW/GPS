package org.privatenav.app.packs

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.privatenav.app.data.SettingsStore
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.CatalogSeen
import org.privatenav.core.pack.InstallProgress
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackDownloader
import org.privatenav.core.pack.PackInstallException
import org.privatenav.core.pack.PackInstaller
import org.privatenav.core.pack.PackRegistry
import org.privatenav.core.pack.PackSource
import org.privatenav.core.pack.PackStore
import org.privatenav.core.pack.SignatureVerifier
import org.privatenav.core.pack.importTar
import org.privatenav.core.net.packHttpClient
import org.privatenav.core.server.ServerJson
import org.privatenav.core.settings.Settings
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

sealed interface PackJob {
    data object Idle : PackJob
    data class Running(val id: String, val progress: InstallProgress) : PackJob
    data class Paused(val id: String) : PackJob
    data class Failed(val id: String, val reason: PackInstallException.Reason?) : PackJob
    data class RolledBack(val id: String, val keptVersion: String) : PackJob
}

/**
 * The app side of packs (spec §7.7): which source, the disclosure, downloads through [PackWorker], import, delete,
 * and the post-install check that confirms a new version or rolls it back. Nothing contacts a pack source before
 * the user has accepted its disclosure sheet.
 */
class PackManager(
    private val context: Context,
    val store: PackStore,
    private val settingsStore: SettingsStore,
    private val settings: StateFlow<Settings>,
    private val scope: CoroutineScope,
    private val allowCleartextLocal: Boolean = false,
    engineValhallaVersion: String? = null,
    private val freeBytes: () -> Long = { store.partialDir.parentFile!!.apply { mkdirs() }.usableSpace },
    private val workManager: () -> WorkManager = { WorkManager.getInstance(context) },
    /** Checks a committed pack before it is confirmed; false rolls it back (spec §7.7 "Checking the new map"). */
    private val check: suspend (InstalledPack) -> Boolean = PackChecks::basic,
    /** Routes the manifest's probe pair on the phone once the basic check passes (spec §7.7). */
    private val probe: suspend (InstalledPack) -> PackProbe.Result = { PackProbe.Result.OK },
) {
    private val _registry = MutableStateFlow(PackRegistry(store.installed()))
    val registry: StateFlow<PackRegistry> = _registry.asStateFlow()

    private val _catalog = MutableStateFlow<List<CatalogEntry>?>(null)
    /** The packs of the last catalog read from the current source; null until one is read. */
    val catalog: StateFlow<List<CatalogEntry>?> = _catalog.asStateFlow()

    fun forgetCatalog() {
        _catalog.value = null
    }

    private val _job = MutableStateFlow<PackJob>(PackJob.Idle)
    val job: StateFlow<PackJob> = _job.asStateFlow()

    val catalogSeen: CatalogSeen = SettingsCatalogSeen(settings, settingsStore::update, scope)

    val installer = PackInstaller(
        store = store,
        verifier = { SignatureVerifier.withTrusted(settings.value.trustedKeys) },
        downloader = { s -> PackDownloader(packHttpClient(s), store.partialDir) },
        freeBytes = freeBytes,
        seen = catalogSeen,
        engineValhallaVersion = engineValhallaVersion,
    )

    /** The catalog entry of a download started in this process (for its name and sizes), if any. */
    fun entryFor(id: String): CatalogEntry? = entries[id]

    /** Entries of downloads started in this process, for Resume, and whether each was allowed mobile data. */
    private val entries = ConcurrentHashMap<String, CatalogEntry>()
    private val mobile = ConcurrentHashMap<String, Boolean>()

    /** From settings.packSourceUrl; GitHub when unset (or when the saved URL is no longer acceptable). */
    fun source(): PackSource = source(settings.value)

    /** The source [s] names (see [source]). */
    fun source(s: Settings): PackSource =
        s.packSourceUrl?.let { PackSource.custom(it, allowCleartextLocal) } ?: PackSource.GITHUB

    /**
     * "Check automatically" (spec §6.6, off by default): a periodic check every 30 days on unmetered Wi-Fi with the
     * battery not low, scheduled only while [Settings.autoUpdateChecks] is on and the current source's sheet was
     * accepted; otherwise any scheduled check is cancelled. Scheduling contacts no one.
     */
    fun syncUpdateChecks(s: Settings) {
        val on = s.autoUpdateChecks && source(s).catalogUrl.toString() in s.disclosedSources
        try {
            val wm = workManager()
            if (on) {
                val req = androidx.work.PeriodicWorkRequestBuilder<UpdateCheckWorker>(UPDATE_DAYS, java.util.concurrent.TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build())
                    // "Once every 30 days" (spec §6.6): the first check is a period away, not when the switch goes on.
                    .setInitialDelay(UPDATE_DAYS, java.util.concurrent.TimeUnit.DAYS)
                    .build()
                wm.enqueueUniquePeriodicWork(UpdateCheckWorker.WORK, androidx.work.ExistingPeriodicWorkPolicy.KEEP, req)
            } else {
                wm.cancelUniqueWork(UpdateCheckWorker.WORK)
            }
        } catch (_: IllegalStateException) {
            // WorkManager not set up (unit tests without it): nothing to schedule or cancel.
        }
    }

    /**
     * The scheduled check: reads the current source's signed catalog and returns the installed packs' newer versions.
     * Nothing when the setting is off or the source's sheet wasn't accepted (no contact then). Never downloads.
     */
    suspend fun backgroundUpdateCheck(): List<CatalogEntry> {
        val s = settingsStore.current()
        if (!s.autoUpdateChecks) return emptyList()
        val src = source(s)
        if (src.catalogUrl.toString() !in s.disclosedSources) return emptyList()
        val entries = try {
            installer.catalog(src).packs.also { _catalog.value = it }
        } catch (e: Exception) {
            // Offline, a bad signature, a broken list: try again at the next period.
            if (e is CancellationException) throw e
            return emptyList()
        }
        settingsStore.update { it.copy(packsCheckedAt = System.currentTimeMillis()) }
        return registry.value.packs.mapNotNull { p ->
            entries.firstOrNull { it.id == p.id && org.privatenav.core.pack.PackFormat.compareVersions(it.version, p.version) > 0 }
        }
    }

    /** The saved settings, read from disk (not the in-memory copy, which may not have loaded yet). */
    suspend fun currentSettings(): Settings = settingsStore.current()

    fun needsDisclosure(source: PackSource): Boolean = source.catalogUrl.toString() !in settings.value.disclosedSources

    /** Records the accepted sheet; returns once [needsDisclosure] sees it. */
    suspend fun acceptDisclosure(source: PackSource) {
        val url = source.catalogUrl.toString()
        settingsStore.update { s -> if (url in s.disclosedSources) s else s.copy(disclosedSources = s.disclosedSources + url) }
        withTimeoutOrNull(5_000) { settings.first { url in it.disclosedSources } }
    }

    /**
     * A new download source (null: GitHub). Queued and running downloads are cancelled first: each is bound to the
     * source whose sheet the user saw, and must never go to another one.
     */
    suspend fun changeSource(url: String?) {
        workManager().cancelAllWorkByTag(TAG)
        entries.clear()
        mobile.clear()
        _job.value = PackJob.Idle
        forgetCatalog()
        settingsStore.update { it.copy(packSourceUrl = url) }
        withTimeoutOrNull(5_000) { settings.first { it.packSourceUrl == url } }
    }

    /** The source's signed catalog. Throws [DisclosureNeeded] (and contacts no one) until the sheet is accepted. */
    suspend fun availablePacks(): List<CatalogEntry> {
        val src = source()
        if (needsDisclosure(src)) throw DisclosureNeeded(src)
        return installer.catalog(src).packs.also { _catalog.value = it }
    }

    /**
     * Queues the download as unique work "pack-<id>"; Wi-Fi only unless the user allowed mobile data for it. The work
     * is bound to the current source, whose sheet must have been accepted (else [DisclosureNeeded], nothing queued).
     * [fromSnapshot]: [entry] comes from the snapshot bundled with the app (first run, spec §15.1), so the worker reads
     * the source's live signed catalog first and installs the version it lists for that pack. [shown]: the source the
     * user's sheet named; when the current source is another one, nothing is queued ([DisclosureNeeded]).
     */
    fun download(
        entry: CatalogEntry,
        overMobileData: Boolean,
        allowOlder: Boolean = false,
        fromSnapshot: Boolean = false,
        shown: PackSource? = null,
    ) {
        val src = source()
        if (needsDisclosure(src) || (shown != null && shown != src)) throw DisclosureNeeded(src)
        entries[entry.id] = entry
        mobile[entry.id] = overMobileData
        val network = if (settings.value.wifiOnly && !overMobileData) NetworkType.UNMETERED else NetworkType.CONNECTED
        val req = OneTimeWorkRequestBuilder<PackWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setInputData(
                workDataOf(
                    PackWorker.KEY_ENTRY to ServerJson.encodeToString(CatalogEntry.serializer(), entry),
                    PackWorker.KEY_OLDER to allowOlder,
                    PackWorker.KEY_SOURCE to src.catalogUrl.toString(),
                    PackWorker.KEY_SNAPSHOT to fromSnapshot,
                ),
            )
            .addTag(TAG)
            .build()
        workManager().enqueueUniqueWork(workName(entry.id), ExistingWorkPolicy.KEEP, req)
        _job.value = PackJob.Running(entry.id, InstallProgress.Downloading("", 0, entry.downloadBytes))
    }

    /** Stops the download; the parts already fetched are kept, so Resume picks up where it stopped. */
    fun pause(id: String) {
        workManager().cancelUniqueWork(workName(id))
        _job.value = PackJob.Paused(id)
    }

    /** Resume and Try again keep the download's own network choice. Throws [DisclosureNeeded] like [download]. */
    fun resume(id: String) {
        val e = entries[id] ?: return
        download(e, overMobileData = mobile[id] ?: false)
    }

    fun mobileDataFor(id: String): Boolean = mobile[id] ?: false

    /**
     * Stops the download and, once its worker has stopped, deletes what it fetched: its staging, and the partial
     * files when no other download is queued. The installed version (if any) stays.
     */
    fun cancel(id: String) {
        val op = workManager().cancelUniqueWork(workName(id))
        val entry = entries.remove(id)
        mobile.remove(id)
        _job.value = PackJob.Idle
        scope.launch(Dispatchers.IO) {
            // Best effort: WorkManager or the file system failing here leaves the files for cleanUp at the next start.
            try {
                runCatching { op.result.get() }
                withTimeoutOrNull(10_000) {
                    while (workManager().getWorkInfosForUniqueWork(workName(id)).get().any { !it.state.isFinished }) delay(50)
                }
                entry?.let { store.discardStaging(it.id, it.version) }
                if (!busy()) deleteParts()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    /** Installs a `.pnpack`. A failure ends the job (no progress card is left) and is thrown to the caller. */
    suspend fun import(uri: Uri): InstalledPack = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("can't open $uri")
            val p = input.use { installer.importTar(it) { prog -> _job.value = PackJob.Running("", prog) } }
            finish(p)
        } catch (e: Exception) {
            if (_job.value is PackJob.Running) _job.value = PackJob.Idle
            throw e
        }
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        store.delete(id)
        settingsStore.update { s -> if (s.lastPackId == id) s.copy(lastPackId = null) else s }
        refresh()
    }

    /**
     * After commit: the databases and the style must open, and the probe trip must route ([PackProbe]). Passing
     * confirms the new version (the previous one is deleted); failing rolls back to it.
     */
    suspend fun checkAndConfirm(pack: InstalledPack): Boolean = withContext(Dispatchers.IO) {
        // A stopped worker (Cancel, lost Wi-Fi, the system) is not a failed check: the cancellation is rethrown before
        // anything is confirmed or rolled back, so the version stays unchecked and the next start checks it again.
        val basic = try {
            check(pack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        val routed = when {
            !basic -> PackProbe.Result.FAILED
            // The process died inside this probe [MAX_PROBE_STARTS] times: a native crash, and running it again would
            // crash again. Once may be the low-memory killer or an app update, so it is run once more (final review,
            // P2 M1): one interruption never leaves a first install without local routing for good.
            store.probeStarts(pack) >= MAX_PROBE_STARTS -> PackProbe.Result.FAILED
            else -> {
                store.beginProbe(pack)
                try {
                    probe(pack)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    PackProbe.Result.FAILED
                } finally {
                    store.endProbe(pack.id)
                }
            }
        }
        // A probe that fails with a version to fall back to rolls back. With nothing to fall back to, the map and search
        // are kept and local routing is off for this version (it says so on route preview). An engine that can't load
        // on this phone is not the pack's fault.
        val keepWithoutRouting = basic && routed == PackProbe.Result.FAILED && !store.hasPrevious(pack.id)
        val ok = basic && (routed != PackProbe.Result.FAILED || keepWithoutRouting)
        if (ok) {
            store.confirm(pack.id, routingBroken = keepWithoutRouting)
            settingsStore.update { it.copy(lastPackId = pack.id) }
        } else {
            store.rollback(pack.id)
            // The version rolled back to may never have been checked itself (a first install whose check was cut
            // short): it is checked now, so an unchecked pack never stays in use.
            store.current(pack.id)?.takeIf { restored -> store.unconfirmed().any { it.id == restored.id && it.version == restored.version } }
                ?.let { restored -> refresh(); checkAndConfirm(restored) }
        }
        refresh()
        ok
    }

    /**
     * Deletes leftovers of finished or abandoned installs (staging, versions no pointer names, partial files older
     * than 7 days), unless a download is queued (its staging is needed).
     */
    suspend fun cleanUp() = withContext(Dispatchers.IO) {
        if (!busy()) store.cleanStale()
    }

    /**
     * At app start: starts WorkManager (so a queued download goes on), checks again each pack committed but not
     * confirmed (the app was killed during "Checking the new map"), then cleans up. Never throws.
     */
    suspend fun startUp() = withContext(Dispatchers.IO) {
        try {
            val wm = workManager()
            for (p in store.unconfirmed()) {
                // Only a download actually running for this pack may hold the check back (it will check its own
                // version). One queued for Wi-Fi could wait for days, so it doesn't.
                val running = wm.getWorkInfosForUniqueWork(workName(p.id)).get().any { it.state == WorkInfo.State.RUNNING }
                // A rollback says so, as after a download (spec §7.2 "didn't pass its checks"; final review, P1 M6).
                if (!running && !checkAndConfirm(p)) {
                    val kept = store.current(p.id)
                    _job.value = if (kept != null) PackJob.RolledBack(p.id, kept.version) else PackJob.Failed(p.id, null)
                }
            }
            cleanUp()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        } finally {
            refresh()
        }
    }

    private fun busy(): Boolean = workManager().getWorkInfosByTag(TAG).get().any { !it.state.isFinished }

    /** Runs one install for [PackWorker]: download, commit, check. Updates [job] as it goes. */
    /**
     * Runs one install for [PackWorker]: download, commit, check. Updates [job] as it goes. [sourceUrl] is the
     * catalog the download was queued from: if the current source is another one, or its sheet isn't accepted, the
     * install is refused before any request.
     */
    internal suspend fun runInstall(
        queued: CatalogEntry,
        sourceUrl: String? = source().catalogUrl.toString(),
        allowOlder: Boolean = false,
        fromSnapshot: Boolean = false,
        progress: (InstallProgress) -> Unit,
    ): Boolean {
        val src = source()
        if (sourceUrl == null || src.catalogUrl.toString() != sourceUrl || needsDisclosure(src)) {
            (_job.value as? PackJob.Running)?.takeIf { it.id == queued.id }?.let { _job.value = PackJob.Idle }
            return false
        }
        val entry = if (!fromSnapshot) queued else try {
            availablePacks().firstOrNull { it.id == queued.id } ?: throw PackInstallException(PackInstallException.Reason.BAD_FORMAT)
        } catch (e: PackInstallException) {
            _job.value = PackJob.Failed(queued.id, e.reason)
            return false
        } catch (_: IOException) {
            _job.value = PackJob.Failed(queued.id, PackInstallException.Reason.DOWNLOAD)
            return false
        }
        entries[entry.id] = entry
        // Downloading progress is reported for the whole pack: bytes of the files before this one plus this one's.
        var before = 0L
        var file = ""
        var last = 0L
        return try {
            val p = installer.install(src, entry, allowOlder) { prog ->
                val overall = if (prog is InstallProgress.Downloading) {
                    if (prog.file != file) { before += last; file = prog.file }
                    last = prog.done
                    InstallProgress.Downloading(prog.file, (before + prog.done).coerceAtMost(entry.downloadBytes), entry.downloadBytes)
                } else {
                    prog
                }
                _job.value = PackJob.Running(entry.id, overall)
                progress(overall)
            }
            finish(p)
            true
        } catch (_: PackCheckFailed) {
            false // job already says RolledBack or Failed
        } catch (e: PackInstallException) {
            _job.value = PackJob.Failed(entry.id, e.reason)
            // A dropped connection keeps what was fetched for Try again, and so does a disk that filled up during
            // commit (the installer already freed a download that ran out of space); any other failure frees it.
            if (e.reason != PackInstallException.Reason.DOWNLOAD && e.reason != PackInstallException.Reason.NOT_ENOUGH_SPACE) {
                store.discardStaging(entry.id, entry.version)
            }
            false
        } catch (e: IOException) {
            _job.value = PackJob.Failed(entry.id, null)
            false
        }
    }

    private suspend fun finish(p: InstalledPack): InstalledPack {
        _job.value = PackJob.Running(p.id, InstallProgress.Verifying)
        if (checkAndConfirm(p)) {
            entries.remove(p.id)
            _job.value = PackJob.Idle
            return p
        }
        val kept = store.current(p.id)
        _job.value = if (kept != null) PackJob.RolledBack(p.id, kept.version) else PackJob.Failed(p.id, null)
        throw PackCheckFailed(p.id, kept?.version)
    }

    private fun refresh() {
        _registry.value = PackRegistry(store.installed())
    }

    private fun deleteParts() {
        store.partialDir.listFiles().orEmpty().forEach { it.delete() }
    }

    class DisclosureNeeded(val source: PackSource) : IllegalStateException("disclosure not accepted for ${source.label}")

    class PackCheckFailed(val id: String, val keptVersion: String?) : IOException("$id failed its check")

    companion object {
        const val TAG = "pack"
        /** "Once a month" (spec §6.6). */
        const val UPDATE_DAYS = 30L
        /** Probes of one version that may start without finishing before it counts as crashing the app. */
        const val MAX_PROBE_STARTS = 2
        fun workName(id: String) = "pack-$id"
    }
}

/** [CatalogSeen] kept in settings: memory first (so a put is seen at once), saved in the background. */
class SettingsCatalogSeen(
    private val settings: StateFlow<Settings>,
    private val update: suspend ((Settings) -> Settings) -> Unit,
    private val scope: CoroutineScope,
) : CatalogSeen {
    private val pending = ConcurrentHashMap<String, String>()

    override fun get(url: String): String? = pending[url] ?: settings.value.catalogSeen[url]

    override fun put(url: String, updated: String) {
        pending[url] = updated
        scope.launch {
            // Runs at the start of every download, when space is tightest. A write that fails (a full disk) is
            // dropped: the value stays in memory for this process, and the next catalog read saves it again.
            try {
                update { it.copy(catalogSeen = it.catalogSeen + (url to updated)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }
}

/**
 * The checks before a new pack is confirmed (spec §7.2): every database opens and reads ([PackDbCheck]: the header,
 * every page, the tables and the FTS index), and the style parses. The probe route runs after these ([PackProbe]).
 */
object PackChecks {
    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun basic(p: InstalledPack): Boolean {
        for (role in org.privatenav.core.pack.PackDbCheck.ROLES) {
            if (p.manifest.file(role) == null) continue
            // The header first: it costs a 16-byte read and rules out anything that isn't SQLite at all.
            if (!startsWith(p.file(role), SQLITE_HEADER)) return false
            if (!org.privatenav.core.pack.PackDbCheck.ok(p.file(role), role)) return false
        }
        val style = File(p.styleDir, "style.json")
        if (!style.isFile) return false
        return try {
            kotlinx.serialization.json.Json.parseToJsonElement(style.readText()) is kotlinx.serialization.json.JsonObject
        } catch (_: Exception) {
            false
        }
    }

    private fun startsWith(f: File, prefix: ByteArray): Boolean {
        if (!f.isFile || f.length() < prefix.size) return false
        val head = ByteArray(prefix.size)
        f.inputStream().use { inp -> var got = 0; while (got < head.size) { val n = inp.read(head, got, head.size - got); if (n < 0) return false; got += n } }
        return head.contentEquals(prefix)
    }
}
