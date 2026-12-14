package org.privatenav.app.ui.maps

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.packs.PackJob
import org.privatenav.app.packs.PackManager
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.pack.PackInstallException
import org.privatenav.core.pack.PackKeys
import org.privatenav.core.pack.PackSource
import org.privatenav.core.pack.PackStore
import org.privatenav.core.pack.TrustedKey
import org.privatenav.core.settings.Settings
import java.io.File
import java.io.IOException
import java.util.Base64

/**
 * The disclosure sheet: who will see the download, and (for one pack) its name and sizes. [source] is the source it
 * names: accepting the sheet accepts that one, never a source the setting changed to since (final review Minor 1).
 */
data class DisclosureUi(val host: String, val github: Boolean, val entry: CatalogEntry?, val source: PackSource? = null)

/** A one-line result shown on the Maps screen. */
sealed interface MapsMessage {
    data class Deleted(val name: String) : MapsMessage
    data class Installed(val name: String) : MapsMessage
    data class ImportFailed(val reason: org.privatenav.core.pack.PackInstallException.Reason?) : MapsMessage
    /** A download couldn't be queued (for instance, settings couldn't be saved). */
    data object DownloadNotStarted : MapsMessage
}

data class MapsUi(
    val installed: List<InstalledPack> = emptyList(),
    val available: List<CatalogEntry>? = null,
    val loading: Boolean = false,
    val listFailed: Boolean = false,
    val sheet: DisclosureUi? = null,
    val job: PackJob = PackJob.Idle,
    /** The pack the job is about, when known (for its name and sizes). */
    val jobEntry: CatalogEntry? = null,
    val message: MapsMessage? = null,
    val sourceLabel: String = "GitHub",
    val github: Boolean = true,
    val wifiOnly: Boolean = true,
    val autoUpdate: Boolean = false,
    val trustedKeys: List<TrustedKey> = emptyList(),
    val sourceUrl: String? = null,
    val checkedAt: Long? = null,
    /** False once the on-device routing engine failed to load in this process: no map gives directions here. */
    val engineAvailable: Boolean = true,
)

/**
 * Settings › Maps and its sub-pages. Nothing reads a pack source until its disclosure sheet was accepted: "Get maps"
 * shows the sheet first, and only "See the maps" (or a download button) accepts it.
 */
class MapsViewModel(
    private val graph: AppGraph,
    private val manager: PackManager = graph.packManager,
    private val fetchCatalog: suspend () -> List<CatalogEntry> = { manager.availablePacks() },
) : ViewModel() {
    private val local = MutableStateFlow(MapsUi())

    val state: StateFlow<MapsUi> = combine(local, manager.registry, manager.job, graph.settings, manager.catalog) { l, reg, job, s, cat ->
        val src = manager.source()
        val id = jobId(job)
        l.copy(
            installed = reg.packs.sortedBy { it.manifest.name },
            available = cat,
            job = job,
            jobEntry = id?.let { i -> manager.entryFor(i) ?: cat?.firstOrNull { it.id == i } },
            sourceLabel = src.label,
            github = src.kind == PackSource.Kind.GITHUB,
            wifiOnly = s.wifiOnly,
            autoUpdate = s.autoUpdateChecks,
            trustedKeys = s.trustedKeys,
            sourceUrl = s.packSourceUrl,
            checkedAt = s.packsCheckedAt,
            engineAvailable = graph.engineCache.available,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MapsUi())

    private fun sheetFor(entry: CatalogEntry?): DisclosureUi {
        val src = manager.source()
        return DisclosureUi(src.label, src.kind == PackSource.Kind.GITHUB, entry, src)
    }

    /** The source the open sheet names (the current one when no sheet is open, as for a direct call). */
    private fun shownSource(): PackSource = local.value.sheet?.source ?: manager.source()

    /** "Get maps": the sheet when this source wasn't disclosed yet, else the list. */
    fun getMaps() {
        if (manager.needsDisclosure(manager.source())) local.value = local.value.copy(sheet = sheetFor(null)) else loadList()
    }

    /** "Check automatically" was turned on while the source's sheet wasn't accepted: it waits for the sheet. */
    private var autoAfterSheet = false

    /**
     * "Check automatically" (off by default). Turning it on for a source whose sheet wasn't accepted shows the sheet
     * first; the setting changes only once it is accepted. Scheduling follows the setting (see AppGraph).
     */
    fun setAutoUpdate(on: Boolean) {
        if (on && manager.needsDisclosure(manager.source())) {
            autoAfterSheet = true
            local.value = local.value.copy(sheet = sheetFor(null))
            return
        }
        autoAfterSheet = false
        set { it.copy(autoUpdateChecks = on) }
    }

    /** "See the maps" on the list sheet. */
    fun acceptAndList(): Job = viewModelScope.launch {
        val shown = shownSource()
        manager.acceptDisclosure(shown)
        // The source changed while the sheet was open: the sheet again, naming the new one.
        if (manager.source() != shown) {
            local.value = local.value.copy(sheet = sheetFor(null)); return@launch
        }
        local.value = local.value.copy(sheet = null)
        if (autoAfterSheet) {
            autoAfterSheet = false
            graph.settingsStore.update { it.copy(autoUpdateChecks = true) }
        }
        loadList().join()
    }

    fun loadList(): Job = viewModelScope.launch {
        if (manager.needsDisclosure(manager.source())) {
            local.value = local.value.copy(sheet = sheetFor(null)); return@launch
        }
        local.value = local.value.copy(loading = true, listFailed = false)
        local.value = try {
            fetchCatalog()
            graph.settingsStore.update { it.copy(packsCheckedAt = System.currentTimeMillis()) }
            local.value.copy(loading = false)
        } catch (_: IOException) {
            local.value.copy(loading = false, listFailed = true)
        } catch (_: PackManager.DisclosureNeeded) {
            local.value.copy(loading = false, sheet = sheetFor(null))
        }
    }

    /** Download or Update on a pack: the sheet with its sizes and the Wi-Fi / mobile data choice. */
    fun choose(entry: CatalogEntry) {
        local.value = local.value.copy(sheet = sheetFor(entry))
    }

    fun dismissSheet() {
        autoAfterSheet = false
        local.value = local.value.copy(sheet = null)
    }

    /** One of the sheet's two download buttons. Mobile data is used only when [overMobileData] (its own button). */
    fun download(entry: CatalogEntry, overMobileData: Boolean, allowOlder: Boolean = false): Job = viewModelScope.launch {
        try {
            val shown = shownSource()
            manager.acceptDisclosure(shown)
            manager.download(entry, overMobileData, allowOlder, shown = shown)
            local.value = local.value.copy(sheet = null, message = null)
        } catch (_: PackManager.DisclosureNeeded) {
            // The acceptance wasn't seen in time (or the source changed): the sheet again, nothing queued.
            choose(entry)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            local.value = local.value.copy(sheet = null, message = MapsMessage.DownloadNotStarted)
        }
    }

    fun pause(id: String) = manager.pause(id)
    fun cancel(id: String) = manager.cancel(id)

    /** Resume after Pause: the same network choice. If the source's sheet isn't accepted, the sheet shows instead. */
    fun resume(id: String) {
        try {
            manager.resume(id)
        } catch (_: PackManager.DisclosureNeeded) {
            manager.entryFor(id)?.let(::choose)
        }
    }

    /** Try again after a failure: the same pack, the same network choice (or the sheet, as for [resume]). */
    fun retry(entry: CatalogEntry) {
        try {
            manager.download(entry, overMobileData = manager.mobileDataFor(entry.id))
        } catch (_: PackManager.DisclosureNeeded) {
            choose(entry)
        }
    }

    fun import(uri: Uri): Job = viewModelScope.launch {
        local.value = local.value.copy(sheet = null, message = null)
        local.value = try {
            val p = manager.import(uri)
            local.value.copy(message = MapsMessage.Installed(p.manifest.name))
        } catch (e: PackInstallException) {
            local.value.copy(message = MapsMessage.ImportFailed(e.reason))
        } catch (e: Exception) {
            // An unreadable file (IOException), or one the app may no longer read (a revoked or foreign URI throws
            // SecurityException): a failed import, never a crash (final review Minor 3).
            if (e is kotlinx.coroutines.CancellationException) throw e
            local.value.copy(message = MapsMessage.ImportFailed(null))
        }
    }

    fun delete(pack: InstalledPack): Job = viewModelScope.launch {
        manager.delete(pack.id)
        local.value = local.value.copy(message = MapsMessage.Deleted(pack.manifest.name))
    }

    fun set(transform: (Settings) -> Settings): Job = viewModelScope.launch { graph.settingsStore.update(transform) }

    /**
     * Saves a custom source; false (and nothing saved) when the address isn't acceptable. Null means GitHub. Queued
     * downloads are cancelled: they were for the old source. The source already set changes nothing (a download
     * queued from it goes on). [onSaved] runs once the setting holds the new source, so the dialog closes only then
     * (final review, P1 M4).
     */
    fun setSource(url: String?, onSaved: () -> Unit = {}): Boolean {
        if (url != null && PackSource.custom(url, org.privatenav.app.BuildConfig.DEBUG) == null) return false
        val next = url?.trim()
        local.value = local.value.copy(listFailed = false)
        viewModelScope.launch {
            if (next != graph.settings.value.packSourceUrl) manager.changeSource(next)
            onSaved()
        }
        return true
    }

    /** Adds a trusted key; false when the public key isn't 32 bytes of base64 or the id is taken by the app's key. */
    fun addKey(name: String, keyId: String, publicKey: String): Boolean {
        val id = keyId.trim()
        val bytes = runCatching { Base64.getDecoder().decode(publicKey.trim()) }.getOrNull()
        if (name.isBlank() || id.isEmpty() || bytes == null || bytes.size != 32 || id in PackKeys.pinned) return false
        set { s -> s.copy(trustedKeys = s.trustedKeys.filterNot { it.keyId == id } + TrustedKey(id, publicKey.trim(), name.trim())) }
        return true
    }

    fun removeKey(keyId: String) = set { s -> s.copy(trustedKeys = s.trustedKeys.filterNot { it.keyId == keyId }) }

    /** Who signed an installed pack: the app's key, a user key's label, or null when unknown. */
    /** This phone's live-traffic mode for [pack]'s version (spec §7.4); null until its probe ran. */
    fun trafficMode(pack: InstalledPack): org.privatenav.app.traffic.TrafficMode? = graph.trafficMode(pack)

    fun signer(pack: InstalledPack): String? {
        val id = runCatching { PackFormat.parseSignature(File(pack.dir, PackStore.SIG).readBytes()).keyId }.getOrNull() ?: return null
        if (id in PackKeys.pinned) return PINNED
        return graph.settings.value.trustedKeys.firstOrNull { it.keyId == id }?.label
    }

    companion object {
        const val PINNED = "\u0000pinned"

        fun jobId(job: PackJob): String? = when (job) {
            PackJob.Idle -> null
            is PackJob.Running -> job.id.ifEmpty { null }
            is PackJob.Paused -> job.id
            is PackJob.Failed -> job.id
            is PackJob.RolledBack -> job.id
        }
    }
}
