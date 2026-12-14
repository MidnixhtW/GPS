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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    val catalogSeen: CatalogSeen = SettingsCatalogSeen(settings, settingsStore, scope)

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

    /** Entries of downloads started in this process, for Resume. */
    private val entries = ConcurrentHashMap<String, CatalogEntry>()

    /** From settings.packSourceUrl; GitHub when unset (or when the saved URL is no longer acceptable). */
    fun source(): PackSource =
        settings.value.packSourceUrl?.let { PackSource.custom(it, allowCleartextLocal) } ?: PackSource.GITHUB

    fun needsDisclosure(source: PackSource): Boolean = source.catalogUrl.toString() !in settings.value.disclosedSources

    suspend fun acceptDisclosure(source: PackSource) {
        val url = source.catalogUrl.toString()
        settingsStore.update { s -> if (url in s.disclosedSources) s else s.copy(disclosedSources = s.disclosedSources + url) }
    }

    /** The source's signed catalog. Throws [DisclosureNeeded] (and contacts no one) until the sheet is accepted. */
    suspend fun availablePacks(): List<CatalogEntry> {
        val src = source()
        if (needsDisclosure(src)) throw DisclosureNeeded(src)
        return installer.catalog(src).packs.also { _catalog.value = it }
    }

    /** Queues the download as unique work "pack-<id>"; Wi-Fi only unless the user allowed mobile data for it. */
    fun download(entry: CatalogEntry, overMobileData: Boolean, allowOlder: Boolean = false) {
        entries[entry.id] = entry
        val network = if (settings.value.wifiOnly && !overMobileData) NetworkType.UNMETERED else NetworkType.CONNECTED
        val req = OneTimeWorkRequestBuilder<PackWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build())
            .setInputData(
                workDataOf(PackWorker.KEY_ENTRY to ServerJson.encodeToString(CatalogEntry.serializer(), entry), PackWorker.KEY_OLDER to allowOlder),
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

    fun resume(id: String) {
        val e = entries[id] ?: return
        download(e, overMobileData = !settings.value.wifiOnly)
    }

    /** Stops the download and deletes what it fetched; the installed version (if any) stays. */
    fun cancel(id: String) {
        workManager().cancelUniqueWork(workName(id))
        entries.remove(id)
        _job.value = PackJob.Idle
        scope.launch(Dispatchers.IO) { store.cleanStale(); deleteParts() }
    }

    suspend fun import(uri: Uri): InstalledPack = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("can't open $uri")
        val p = input.use { installer.importTar(it) { prog -> _job.value = PackJob.Running("", prog) } }
        finish(p)
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        store.delete(id)
        settingsStore.update { s -> if (s.lastPackId == id) s.copy(lastPackId = null) else s }
        refresh()
    }

    /**
     * After commit: the databases and the style must open, and (from P2) the probe trip must route. Passing confirms
     * the new version (the previous one is deleted); failing rolls back to it.
     */
    suspend fun checkAndConfirm(pack: InstalledPack): Boolean = withContext(Dispatchers.IO) {
        val ok = try { check(pack) } catch (_: Exception) { false }
        if (ok) {
            store.confirm(pack.id)
            settingsStore.update { it.copy(lastPackId = pack.id) }
        } else {
            store.rollback(pack.id)
        }
        refresh()
        ok
    }

    /** Deletes leftovers of finished or abandoned installs, unless a download is queued (its staging is needed). */
    suspend fun cleanUp() = withContext(Dispatchers.IO) {
        val busy = workManager().getWorkInfosByTag(TAG).get().any { !it.state.isFinished }
        if (!busy) { store.cleanStale(); deleteParts() }
    }

    /** Runs one install for [PackWorker]: download, commit, check. Updates [job] as it goes. */
    internal suspend fun runInstall(entry: CatalogEntry, allowOlder: Boolean = false, progress: (InstallProgress) -> Unit): Boolean {
        entries[entry.id] = entry
        // Downloading progress is reported for the whole pack: bytes of the files before this one plus this one's.
        var before = 0L
        var file = ""
        var last = 0L
        return try {
            val p = installer.install(source(), entry, allowOlder) { prog ->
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
        fun workName(id: String) = "pack-$id"
    }
}

/** [CatalogSeen] kept in settings: memory first (so a put is seen at once), saved in the background. */
class SettingsCatalogSeen(
    private val settings: StateFlow<Settings>,
    private val store: SettingsStore,
    private val scope: CoroutineScope,
) : CatalogSeen {
    private val pending = ConcurrentHashMap<String, String>()

    override fun get(url: String): String? = pending[url] ?: settings.value.catalogSeen[url]

    override fun put(url: String, updated: String) {
        pending[url] = updated
        scope.launch { store.update { it.copy(catalogSeen = it.catalogSeen + (url to updated)) } }
    }
}

/** P1's checks before a new pack is confirmed. Opening the databases with the bundled SQLite comes in P3. */
object PackChecks {
    private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    fun basic(p: InstalledPack): Boolean {
        for (role in listOf("search", "data")) {
            if (p.manifest.file(role) == null) continue
            if (!startsWith(p.file(role), SQLITE_HEADER)) return false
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
