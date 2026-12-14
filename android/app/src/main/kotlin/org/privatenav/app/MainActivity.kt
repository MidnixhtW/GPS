package org.privatenav.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PrivateNavTheme
import org.privatenav.core.settings.Settings
import org.privatenav.core.theme.resolveDark
import java.time.ZonedDateTime

/**
 * Holds the router and the per-screen view model stores across configuration changes. The start screen
 * depends on whether first run is done, and is the driving screen when a trip is still running (the task was
 * swiped away mid-trip while Ferrostar's foreground service kept guiding).
 */
class ShellViewModel(val graph: AppGraph) : ViewModel() {
    val stores = EntryStores()
    private val _router = MutableStateFlow<AppRouter?>(null)
    val router: StateFlow<AppRouter?> = _router

    init {
        viewModelScope.launch {
            val s = graph.settingsStore.current()
            _router.value = AppRouter(if (s.onboarded) Screen.Map else Screen.Welcome, stores).also { r ->
                if (s.onboarded && graph.tripRunning()) r.go(Screen.Navigating)
            }
        }
    }

    override fun onCleared() = stores.clearAll()
}

inline fun <reified T : ViewModel> factory(crossinline create: () -> T) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
}

class MainActivity : ComponentActivity() {
    private val graph get() = (application as PrivateNavApp).graph

    /** Volume-down twice or the headset button, only while the driving screen is shown. */
    private val keys by lazy {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        HandsFreeKeys(
            org.privatenav.core.nav.HandsFreeTrigger(android.os.SystemClock::uptimeMillis),
            { graph.handsFreeKeyTarget() },
        ) { delay, run -> main.postDelayed(run, delay) }
    }

    // onKeyDown, not dispatchKeyEvent: androidx's ComponentActivity marks dispatchKeyEvent restricted (lint RestrictedApi).
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (keys.onKeyDown(keyCode, event.repeatCount)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleShortcut(intent)
        handleOpenMaps(intent)
    }

    /**
     * Acts on the "Report hazard" shortcut. A task brought back from Recents re-delivers the intent that first started
     * it, with FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY set; that flag is what keeps it from reporting again. Clearing the
     * action only stops this activity instance from seeing it twice (the task's base intent is unchanged).
     */
    private fun handleShortcut(intent: android.content.Intent?) {
        if (intent?.action != ACTION_REPORT_HAZARD) return
        setIntent(android.content.Intent(intent).setAction(null))
        if (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        graph.shortcutReport()
    }

    /** The "map update available" notification: open Settings › Maps once the screens are ready. */
    private fun handleOpenMaps(intent: android.content.Intent?) {
        if (intent?.action != ACTION_OPEN_MAPS) return
        setIntent(android.content.Intent(intent).setAction(null))
        if (intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        graph.openMapsRequest.value = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = graph
        if (savedInstanceState == null) {
            handleShortcut(intent)
            handleOpenMaps(intent)
        }
        // Once per process: resume queued map downloads, re-check a pack left unconfirmed, clean up leftovers.
        graph.startPacks()
        setContent {
            val shell: ShellViewModel = viewModel(factory = factory { ShellViewModel(graph) })
            val router by shell.router.collectAsState()
            val settings by graph.settings.collectAsState()
            val dark = rememberDark(graph, settings)
            val reduced = org.privatenav.app.ui.components.reducedMotion(this)
            PrivateNavTheme(dark) {
                androidx.compose.runtime.CompositionLocalProvider(org.privatenav.app.ui.components.LocalReducedMotion provides reduced) {
                Surface(color = LocalPnPalette.current.surface, modifier = Modifier.fillMaxSize()) {
                    router?.let { r ->
                        val entries by r.entries.collectAsState()
                        androidx.compose.runtime.LaunchedEffect(r) {
                            graph.openMapsRequest.collect { if (it) { r.openMaps(); graph.openMapsRequest.value = false } }
                        }
                        BackHandler(enabled = true) { if (!r.back()) finish() }
                        AppContent(graph, r, entries.last(), shell.stores)
                    } ?: Box(Modifier.fillMaxSize())
                }
                }
            }
        }
    }
}

/** The launcher shortcut "Report hazard" ([ReportShortcut]). */
const val ACTION_REPORT_HAZARD = "org.privatenav.app.action.REPORT_HAZARD"

/** The "map update available" notification's tap: opens Settings › Maps. */
const val ACTION_OPEN_MAPS = "org.privatenav.app.action.OPEN_MAPS"

/** Day or night, re-evaluated every minute from the phone's clock and last GPS fix (never the network). */
@Composable
fun rememberDark(graph: AppGraph, settings: Settings): Boolean {
    val dark by produceState(resolveDark(settings.theme, ZonedDateTime.now(), graph.gps.lastFix), settings.theme) {
        while (true) {
            value = resolveDark(settings.theme, ZonedDateTime.now(), graph.gps.lastFix)
            delay(60_000)
        }
    }
    return dark
}
