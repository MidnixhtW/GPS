package org.privatenav.app.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.AppRouter
import org.privatenav.app.Screen
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.CommunityEntry
import org.privatenav.core.server.Server

/** First run. Nothing is contacted until the user picks a server and confirms (or presses Check). */
class OnboardingViewModel(private val graph: AppGraph, private val router: AppRouter) : ViewModel() {
    val community: List<CommunityEntry> get() = graph.community

    private val _selected = MutableStateFlow<CommunityEntry?>(null)
    val selected: StateFlow<CommunityEntry?> = _selected.asStateFlow()

    /** A server found with "Use another server"; when set it is the selection. */
    private val _other = MutableStateFlow<Server?>(null)
    val other: StateFlow<Server?> = _other.asStateFlow()

    /** Result of the last check (Check button or confirm), shown under the field or button. */
    private val _check = MutableStateFlow<CheckResult?>(null)
    val check: StateFlow<CheckResult?> = _check.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    val shareSpeeds: StateFlow<Boolean> get() = _shareSpeeds
    private val _shareSpeeds = MutableStateFlow(graph.settings.value.shareSpeeds)

    val primaryName: String? get() = graph.serverRepository.registry.value.primary?.info?.name

    /** Name for the primary button: null means nothing selected yet. */
    val choiceName: String? get() = _other.value?.info?.name ?: _selected.value?.name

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

    fun setShareSpeeds(on: Boolean) {
        _shareSpeeds.value = on
        viewModelScope.launch { graph.settingsStore.update { it.copy(shareSpeeds = on) } }
    }

    fun finish() {
        viewModelScope.launch {
            graph.settingsStore.update { it.copy(onboarded = true, shareSpeeds = _shareSpeeds.value) }
        }
        router.replaceAll(Screen.Map)
    }
}
