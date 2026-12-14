package org.privatenav.app.ui.onboarding

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.app.packs.PackManager
import org.privatenav.app.ui.maps.DisclosureUi
import org.privatenav.core.pack.CatalogEntry
import org.privatenav.core.pack.PackInstallException
import org.privatenav.core.pack.PackSource
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.CommunityEntry
import org.privatenav.core.server.Server

/**
 * First run (spec §7.8): Welcome, Get your map, Allow location, Reports and traffic (optional), then the map. "I use my
 * own server" takes the v1 server step instead of the map. Nothing is contacted until the user confirms: the map list is
 * bundled, a download first shows its disclosure sheet, and a server or hub is checked only when picked.
 */
class OnboardingViewModel(private val graph: AppGraph, private val router: AppRouter) : ViewModel() {
    val community: List<CommunityEntry> get() = graph.community

    /** The maps "Get your map" lists: the bundled snapshot of the catalog. */
    val packs: List<CatalogEntry> get() = graph.packSnapshot

    private val _pack = MutableStateFlow<CatalogEntry?>(null)
    val pack: StateFlow<CatalogEntry?> = _pack.asStateFlow()

    private val sheetEntry = MutableStateFlow<CatalogEntry?>(null)

    /** The download sheet for the chosen map, naming the current source (it may change under "Other source"). */
    val sheet: StateFlow<DisclosureUi?> = combine(sheetEntry, graph.settings) { e, _ ->
        e?.let {
            val src = graph.packManager.source()
            DisclosureUi(src.label, src.kind == PackSource.Kind.GITHUB, it, src)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Why the last import failed (null: its reason is unknown); unset while nothing failed. */
    private val _importFailed = MutableStateFlow<ImportFailure?>(null)
    val importFailed: StateFlow<ImportFailure?> = _importFailed.asStateFlow()

    data class ImportFailure(val reason: PackInstallException.Reason?)

    private val _downloadNotStarted = MutableStateFlow(false)
    val downloadNotStarted: StateFlow<Boolean> = _downloadNotStarted.asStateFlow()

    private val _selected = MutableStateFlow<CommunityEntry?>(null)
    val selected: StateFlow<CommunityEntry?> = _selected.asStateFlow()

    /** A server found with "Use another server" (or a hub with "Add by address"); when set it is the selection. */
    private val _other = MutableStateFlow<Server?>(null)
    val other: StateFlow<Server?> = _other.asStateFlow()

    /** Result of the last check (Check button or confirm), shown under the field or button. */
    private val _check = MutableStateFlow<CheckResult?>(null)
    val check: StateFlow<CheckResult?> = _check.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** The community entry being checked on Reports and traffic, and failed checks by address. */
    private val _checkingHub = MutableStateFlow<String?>(null)
    val checkingHub: StateFlow<String?> = _checkingHub.asStateFlow()
    private val _hubErrors = MutableStateFlow<Map<String, CheckResult>>(emptyMap())
    val hubErrors: StateFlow<Map<String, CheckResult>> = _hubErrors.asStateFlow()

    val servers: StateFlow<List<Server>> get() = graph.serverRepository.servers

    val shareSpeeds: StateFlow<Boolean> get() = _shareSpeeds
    private val _shareSpeeds = MutableStateFlow(graph.settings.value.shareSpeeds)

    val primaryName: String? get() = graph.serverRepository.registry.value.primary?.info?.name

    /** True once a server or hub is saved: location then goes to it, and speeds can be shared. */
    val hasServer: Boolean get() = graph.serverRepository.registry.value.servers.isNotEmpty()

    /** Name for the primary button: null means nothing selected yet. */
    val choiceName: String? get() = _other.value?.info?.name ?: _selected.value?.name

    // --- Get your map -----------------------------------------------------------------------------------------------

    fun choosePack(entry: CatalogEntry) {
        _pack.value = entry
    }

    /** "Get the {name} map": the disclosure sheet. Nothing is contacted. */
    fun openSheet() {
        _downloadNotStarted.value = false
        sheetEntry.value = _pack.value ?: return
    }

    fun dismissSheet() {
        sheetEntry.value = null
    }

    /**
     * One of the sheet's download buttons: the sheet is accepted for this source and the download queued (Wi-Fi only
     * unless [overMobileData]). Its worker reads the live signed catalog when it runs, so nothing is fetched here.
     */
    fun download(overMobileData: Boolean) {
        val entry = sheetEntry.value ?: return
        viewModelScope.launch {
            val manager = graph.packManager
            try {
                // The source the sheet named; if the setting changed since, download refuses and the sheet stays.
                val shown = sheet.value?.source ?: manager.source()
                manager.acceptDisclosure(shown)
                manager.download(entry, overMobileData, fromSnapshot = true, shown = shown)
                sheetEntry.value = null
                router.go(Screen.AllowLocation)
            } catch (_: PackManager.DisclosureNeeded) {
                // The acceptance wasn't seen in time (or the source changed): the sheet stays, nothing queued.
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                sheetEntry.value = null
                _downloadNotStarted.value = true
            }
        }
    }

    /** "Import a map file": installs the file; the next step follows once it is on the phone. */
    fun import(uri: Uri) {
        sheetEntry.value = null
        _importFailed.value = null
        viewModelScope.launch {
            try {
                graph.packManager.import(uri)
                router.go(Screen.AllowLocation)
            } catch (e: PackInstallException) {
                _importFailed.value = ImportFailure(e.reason)
            } catch (e: Exception) {
                // An unreadable file, or one the app may no longer read (SecurityException): never a crash.
                if (e is kotlinx.coroutines.CancellationException) throw e
                _importFailed.value = ImportFailure(null)
            }
        }
    }

    /** "I use my own server": the v1 flow (choose a server, then allow location, then the map). */
    fun useOwnServer() = router.go(Screen.ChooseServer)

    // --- Choose a server (v1) and Reports and traffic -----------------------------------------------------------------

    fun select(entry: CommunityEntry) {
        _selected.value = entry
        _other.value = null
        _check.value = null
    }

    fun checkOther(address: String) {
        viewModelScope.launch {
            _checking.value = true
            val r = graph.checker.check(address)
            _checking.value = false
            _check.value = r
            if (r is CheckResult.Found) {
                _other.value = r.server
                _selected.value = null
            }
        }
    }

    /** Checks the chosen server (only that address), adds it as primary and moves on. */
    suspend fun confirm(): Boolean {
        val server = _other.value ?: run {
            val entry = _selected.value ?: return false
            _checking.value = true
            val r = graph.checker.check(entry.address)
            _checking.value = false
            _check.value = r
            (r as? CheckResult.Found)?.server ?: return false
        }
        graph.serverRepository.add(server, makePrimary = true)
        router.go(Screen.AllowLocation)
        return true
    }

    fun confirmAsync() {
        viewModelScope.launch { confirm() }
    }

    /** Reports and traffic: checks the community hub's address (only that one) and saves it. */
    fun addHub(entry: CommunityEntry) {
        viewModelScope.launch {
            _checkingHub.value = entry.address
            val r = graph.checker.check(entry.address)
            _checkingHub.value = null
            if (r is CheckResult.Found) {
                _hubErrors.value -= entry.address
                add(r.server)
            } else {
                _hubErrors.value += (entry.address to r)
            }
        }
    }

    /** Reports and traffic: saves the hub found with "Add by address". */
    fun addOther() {
        val s = _other.value ?: return
        viewModelScope.launch { add(s) }
    }

    private suspend fun add(s: Server) {
        val first = graph.serverRepository.registry.value.servers.isEmpty()
        graph.serverRepository.add(s, makePrimary = first)
    }

    fun setShareSpeeds(on: Boolean) {
        _shareSpeeds.value = on
        viewModelScope.launch { graph.settingsStore.update { it.copy(shareSpeeds = on) } }
    }

    /** After Allow location: with no server or hub saved, the optional Reports and traffic step; else the map. */
    fun afterLocation() {
        if (hasServer) finish() else router.go(Screen.ReportsTraffic)
    }

    fun finish() {
        viewModelScope.launch {
            // First run offered maps itself, so the v1.1 migration card is not for this install (spec §10).
            graph.settingsStore.update { it.copy(onboarded = true, shareSpeeds = _shareSpeeds.value, migrationCardShown = true) }
        }
        router.replaceAll(Screen.Map)
    }
}
