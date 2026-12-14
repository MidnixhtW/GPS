package org.privatenav.core.server

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Marks the server unreachable after [failuresToMarkDown] consecutive failures; one success clears it. */
class ServerHealth(private val failuresToMarkDown: Int = 2) {
    private val _reachable = MutableStateFlow(true)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()
    private var failures = 0

    @Synchronized fun onSuccess() {
        failures = 0
        _reachable.value = true
    }

    @Synchronized fun onFailure() {
        failures++
        if (failures >= failuresToMarkDown) _reachable.value = false
    }
}
