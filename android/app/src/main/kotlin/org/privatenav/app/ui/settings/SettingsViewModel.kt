package org.privatenav.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.CommunityEntry
import org.privatenav.core.server.Server
import org.privatenav.core.settings.Settings

/** Settings, the server list and What We Send. Checking an address contacts only that address. */
class SettingsViewModel(private val graph: AppGraph) : ViewModel() {
    val settings: StateFlow<Settings> = graph.settings
    val servers: StateFlow<List<Server>> = graph.serverRepository.servers
    val community: List<CommunityEntry> get() = graph.community

    /** Installed map packs, for the Maps row and What We Send. */
    val packs: StateFlow<org.privatenav.core.pack.PackRegistry> = graph.packManager.registry

    /** Camera alerts here: the pack the phone is in (or the map shown), else the server (spec §7.3). */
    fun cameraOffer(): org.privatenav.app.CameraOffer = graph.cameraOffer(graph.gps.lastFix)

    /** Who serves map downloads right now ("GitHub" or a host). */
    fun packSourceLabel(): String = graph.packManager.source().label

    private val _check = MutableStateFlow<CheckResult?>(null)
    /** Result of the last "Add by address" check. */
    val check: StateFlow<CheckResult?> = _check.asStateFlow()

    private val _checking = MutableStateFlow<String?>(null)
    /** The address being checked right now, if any. */
    val checking: StateFlow<String?> = _checking.asStateFlow()

    private val _communityErrors = MutableStateFlow<Map<String, CheckResult>>(emptyMap())
    /** Failed checks of community entries, by address. */
    val communityErrors: StateFlow<Map<String, CheckResult>> = _communityErrors.asStateFlow()

    /** Saves a change. Turning "Remember recent places" off also deletes the recents already kept. */
    fun set(transform: (Settings) -> Settings): Job = viewModelScope.launch {
        graph.settingsStore.update(transform)
        if (!graph.settingsStore.current().rememberRecents) graph.placesStore.clearRecents()
    }

    fun check(address: String): Job = viewModelScope.launch {
        _checking.value = address
        _check.value = null
        val r = graph.checker.check(address.trim())
        _checking.value = null
        _check.value = r
    }

    /** Adds a found server; the first server becomes primary. */
    fun add(server: Server): Job = viewModelScope.launch {
        graph.serverRepository.add(server, makePrimary = servers.value.isEmpty())
        if ((_check.value as? CheckResult.Found)?.server?.address == server.address) _check.value = null
    }

    /** Checks a community entry's address (and only that one), then adds it. */
    fun addCommunity(entry: CommunityEntry): Job = viewModelScope.launch {
        _checking.value = entry.address
        val r = graph.checker.check(entry.address)
        _checking.value = null
        if (r is CheckResult.Found) {
            _communityErrors.value = _communityErrors.value - entry.address
            graph.serverRepository.add(r.server, makePrimary = servers.value.isEmpty())
        } else {
            _communityErrors.value = _communityErrors.value + (entry.address to r)
        }
    }

    fun remove(address: String): Job = viewModelScope.launch { graph.serverRepository.remove(address) }

    fun makePrimary(address: String): Job = viewModelScope.launch { graph.serverRepository.makePrimary(address) }
}
