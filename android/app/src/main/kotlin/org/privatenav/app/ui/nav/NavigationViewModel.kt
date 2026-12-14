package org.privatenav.app.ui.nav

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.privatenav.app.AppGraph
import org.privatenav.app.R
import org.privatenav.app.routing.DriveSource
import org.privatenav.app.routing.DriveState
import org.privatenav.app.routing.RouteSource
import org.privatenav.app.routing.RouteSummary
import org.privatenav.app.voice.ControllableClipPlayer
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Tile12
import org.privatenav.core.hub.HubException
import org.privatenav.core.hub.ReportType
import org.privatenav.core.nav.CoverageEvent
import org.privatenav.core.nav.CoverageTracker
import org.privatenav.core.nav.FasterRoute
import org.privatenav.core.nav.Odometer
import org.privatenav.core.nav.OverspeedMonitor
import org.privatenav.core.nav.Prompt
import org.privatenav.core.nav.PromptArbiter
import org.privatenav.core.nav.RecheckPolicy
import org.privatenav.core.nav.RouteChoice
import org.privatenav.core.nav.StillThere
import org.privatenav.core.routing.closuresOn
import org.privatenav.core.routing.reportsOn
import org.privatenav.core.settings.Units
import org.privatenav.core.speeds.Fix
import org.privatenav.core.speeds.SegmentMatcher
import org.privatenav.core.speeds.SpeedSampler
import org.privatenav.core.speeds.SpeedUploadQueue
import org.privatenav.core.speeds.slowMetersOn
import org.privatenav.core.voice.PhraseAssembler
import org.privatenav.core.voice.VoiceMode
import kotlin.random.Random

/** The "Along the route" sheet: the four tiles, or one kind's list (empty when nothing was found). */
sealed interface FindUi {
    data object Menu : FindUi
    data class Results(val kind: org.privatenav.core.poi.PoiKind, val items: List<org.privatenav.core.poi.Found>, val outside: Boolean = false) : FindUi
}

enum class Pill { OUTSIDE_AREA, BACK_IN_AREA, UNREACHABLE, OFF_ROUTE_OUTSIDE, REROUTING }

data class NavUi(
    val drive: DriveState = DriveState(),
    val prompt: Prompt? = null,
    val promptSecondsLeft: Int? = null,
    val pill: Pill? = null,
    val overspeed: Boolean = false,
    val units: Units = Units.MILES,
    val muted: Boolean = false,
    val reportVisible: Boolean = true,
    val arrived: Boolean = false,
    val toast: String? = null,
    val serverName: String? = null,
    val destinationName: String? = null,
    /** The nearest speed or red-light camera ahead, when camera alerts are on and the server offers them. */
    val camera: org.privatenav.core.nav.CameraAlert? = null,
    /** The Find sheet while it is open. */
    val find: FindUi? = null,
    /** "Save parking spot" was used on the arrival card. */
    val parkingSaved: Boolean = false,
    /** The simplified junction view for the next maneuver, when it has 2+ lanes and is within 800 m. */
    val junction: org.privatenav.core.nav.JunctionModel? = null,
    /** Heads-up display: the screen mirrored for reflection in the windshield. */
    val hud: Boolean = false,
)

/**
 * Orchestrates a trip: coverage, prompts, speed sharing, reports along the route, rechecks and voice.
 * Nothing about the trip is stored; ending or arriving drops everything still pending.
 */
class NavigationViewModel(
    private val graph: AppGraph,
    private val drive: DriveSource,
    private val routes: RouteSource,
    private val nowMs: () -> Long = graph.nowMs,
    private val player: ControllableClipPlayer = graph.clipPlayer,
    private val random: Random = Random.Default,
    private val onExit: () -> Unit = {},
    private val tickMs: Long = 1_000,
    private val recheckMs: Long = 180_000,
    scope: CoroutineScope? = null,
) : ViewModel() {
    private val scope: CoroutineScope = scope ?: viewModelScope
    private val _state = MutableStateFlow(NavUi(units = graph.settings.value.units, muted = player.muted.value, reportVisible = graph.hasHub()))
    val state: StateFlow<NavUi> = _state.asStateFlow()

    private val arbiter = PromptArbiter(nowMs)
    private val tracker = CoverageTracker({ p -> graph.serverRepository.registry.value.covers(p) })
    private val odometer = Odometer()
    private val sampler = SpeedSampler()
    private val overspeed = OverspeedMonitor({ graph.settings.value.units }, { graph.settings.value.overspeed })
    private val recheck = RecheckPolicy(nowMs)
    private val asked = HashSet<String>()
    private val candidates = HashMap<String, RouteSummary>()
    private var seenClosures = emptySet<String>()
    private var seenCrashes = emptySet<String>()
    private var position: LatLng? = null
    private var wasOffRoute = false
    private var ended = false
    private var toastJob: Job? = null
    private var backInAreaUntil = 0L
    private val cameras = org.privatenav.core.nav.CameraAlerts()
    private var findShownAt = 0L

    val queue = SpeedUploadQueue(
        scope = this.scope,
        random = random,
        nowMs = nowMs,
        canSend = { speedSharingAllowed() },
        takesKeys = { server -> graph.serverRepository.registry.value.servers.firstOrNull { it.address == server }?.info?.features?.speeds == true },
        // To the server whose area covered the segment, over a fresh connection; dropped if it's no longer saved.
        send = { item, server -> graph.hubAt(server)?.submitSpeed(item) },
    )

    private var started = false

    private val _haptics = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** One event per spoken maneuver; the screen turns it into a short vibration. */
    val haptics: kotlinx.coroutines.flow.SharedFlow<Unit> = _haptics

    fun maneuverPlayed() {
        _haptics.tryEmit(Unit)
    }

    private var sawNavigating = false
    private var loadingTile: String? = null
    private var lastAreaName: String? = null

    /** One-tap reporting at the driver's position; the tone respects voice mode and mute. */
    val report = org.privatenav.app.ui.report.ReportController(
        graph, this.scope,
        position = { drive.drive.value.position ?: position },
        tone = { speak(listOf("report_sent_tone"), alert = true) },
    )

    /**
     * A hands-free press (volume-down twice, headset button, or the "Report hazard" shortcut): a report of the
     * chosen type goes straight to the 5 s Undo window, and is said out loud. A press while one is pending is Undo.
     * Nothing happens with the setting off (the shortcut is its own explicit choice), with no fix, or outside the area.
     */
    fun handsFree(fromShortcut: Boolean = false) {
        if (!fromShortcut && !graph.settings.value.handsFreeReport) return
        if (handsFreePending()) handsFreeCancel() else handsFreeStart(fromShortcut)
    }

    /** The pending report hands-free keys or the shortcut started; a report from the sheet is never theirs. */
    private var handsFreeReport: org.privatenav.core.reports.ReportFlowState? = null

    /** A report the keys or the shortcut started is waiting out its Undo window (they may cancel only that one). */
    fun handsFreePending(): Boolean {
        if (ended || !report.pending()) return false
        return report.state.value === handsFreeReport
    }

    /** Undo of a pending hands-free or shortcut report; true when there was one. */
    fun handsFreeCancel(): Boolean {
        if (!handsFreePending()) return false
        report.undo()
        speak(PhraseAssembler.reportCanceled(), alert = true)
        return true
    }

    /** A quick report: the shortcut's hazard, or the type chosen in Settings. True when one started. */
    fun handsFreeStart(fromShortcut: Boolean): Boolean {
        if (ended || report.pending()) return false // a sheet report's own Undo is the only way to cancel it
        if (!fromShortcut && !graph.settings.value.handsFreeReport) return false
        if (!graph.hasHub() || !tracker.inside) return false
        val type = if (fromShortcut) ReportType.HAZARD else graph.settings.value.handsFreeType
        if (!report.quick(type)) return false
        handsFreeReport = report.state.value
        speak(PhraseAssembler.handsFree(type), alert = true)
        return true
    }

    /** What the keys and the shortcut act on while this screen is shown. */
    fun handsFreeTarget(): org.privatenav.app.HandsFreeTarget = object : org.privatenav.app.HandsFreeTarget {
        override fun pending() = handsFreePending()
        override fun cancel() = handsFreeCancel()
        override fun start(fromShortcut: Boolean) = handsFreeStart(fromShortcut)
    }

    /** Speeds go out only with sharing on, inside a server's area, while navigating. */
    fun speedSharingAllowed(): Boolean =
        graph.settings.value.shareSpeeds && tracker.inside && drive.drive.value.navigating && !ended

    fun start() {
        if (started) return
        started = true
        queue.tripStarted()
        _state.value = _state.value.copy(
            serverName = graph.serverRepository.registry.value.primary?.info?.name,
            destinationName = graph.tripStops.value.lastOrNull()?.name,
        )
        scope.launch { drive.fixes.collect { onFix(it) } }
        scope.launch { drive.drive.collect { onDrive(it) } }
        scope.launch { player.muted.collect { m -> _state.value = _state.value.copy(muted = m) } }
        scope.launch { arbiter.current.collect { onPromptShown(it) } }
        scope.launch { graph.maneuverCues.collect { maneuverPlayed() } }
        if (tickMs > 0) scope.launch { while (isActive) { delay(tickMs); tick() } }
        if (recheckMs > 0) scope.launch { while (isActive) { delay(recheckMs); refreshAndRecheck() } }
    }

    // --- per fix ---------------------------------------------------------------------------------

    suspend fun onFix(fix: Fix) {
        if (ended) return
        position = fix.at
        odometer.onFix(fix)
        queue.onOdometer(odometer.meters)

        graph.serverRepository.registry.value.serverFor(fix.at)?.let { lastAreaName = it.info.name }
        when (tracker.update(fix.at)) {
            CoverageEvent.LEFT -> {
                arbiter.offer(Prompt.LeftArea(lastAreaName ?: _state.value.serverName ?: ""))
            }
            CoverageEvent.RETURNED -> {
                arbiter.withdraw(org.privatenav.core.nav.PromptKind.LEFT_AREA)
                backInAreaUntil = nowMs() + BACK_IN_AREA_MS
                speak(PhraseAssembler.backInArea(), alert = true)
            }
            null -> Unit
        }

        matchSpeed(fix)
        checkStillThere()
        checkCameras(fix.at)

        val d = drive.drive.value
        val o = overspeed.update(d.speedKmh, d.limitKmh, nowMs())
        if (o.playTone) speak(PhraseAssembler.overspeed(), alert = true)
        _state.value = _state.value.copy(overspeed = o.over)
        tick()
    }

    /**
     * Never waits on the network: a fix uses the segment tile already in memory, and a missing tile is
     * fetched in the background (failures are remembered for a minute by the cache), so a slow server
     * can't stall prompts, overspeed or coverage.
     */
    private fun matchSpeed(fix: Fix) {
        // The hub the item would go to; none covering this spot means nothing is sampled.
        val server = graph.speedServerAt(fix.at) ?: return sampler.reset()
        // Inside a pack the segments come from its data.sqlite; elsewhere from the server's segment tiles (spec §7.3).
        val candidates = if (graph.settings.value.shareSpeeds) {
            val tile = Tile12.of(fix.at)
            graph.cachedSegments(fix.at, tile) ?: run {
                val key = tile.path
                if (loadingTile != key) {
                    loadingTile = key
                    val at = fix.at
                    scope.launch {
                        try { graph.segments(at, tile) } finally { if (loadingTile == key) loadingTile = null }
                    }
                }
                emptyList()
            }
        } else {
            emptyList()
        }
        val matched = SegmentMatcher.match(fix, candidates)
        sampler.onFix(fix, matched, odometer.meters, server.address)?.let(queue::onCompleted)
    }

    private fun checkStillThere() {
        val line = drive.routeLine.value ?: return
        val along = drive.drive.value.alongM ?: return
        if (!tracker.inside) return
        val c = StillThere.candidate(line, along, graph.reportRepository.reports.value, asked, graph.reportRepository.ownIds.value) ?: return
        asked += c.first.id
        arbiter.offer(Prompt.StillThere(c.first, c.second))
    }

    /**
     * Cameras come from the places already loaded for the trip (the pack's, or the server's place tiles); nothing extra
     * is asked. Shown only when the user turned alerts on and the pack or server covering this spot allows them.
     */
    private fun checkCameras(at: LatLng) {
        // Inside a pack its features.camera_alerts decides; elsewhere the server covering this spot (spec §7.3).
        val allowed = graph.settings.value.cameraAlerts && graph.cameraOffer(at).offered
        val line = drive.routeLine.value
        val along = drive.drive.value.alongM
        if (!allowed || line == null || along == null) {
            if (_state.value.camera != null) _state.value = _state.value.copy(camera = null)
            return
        }
        val places = graph.reportRepository.places.value
        val fresh = cameras.newAlert(line, along, places)
        if (fresh != null) speak(PhraseAssembler.camera(fresh.poi.kind), alert = true)
        _state.value = _state.value.copy(camera = fresh ?: cameras.next(line, along, places))
    }

    // --- drive state ------------------------------------------------------------------------------

    private fun onDrive(d: DriveState) {
        if (ended) return
        if (d.navigating) sawNavigating = true
        if (sawNavigating && !d.navigating && !d.arrived) {
            // Guidance was stopped from outside the screen (the notification's Stop action): leave too.
            end()
            return
        }
        if (d.arrived && !_state.value.arrived) {
            arrive()
            return
        }
        val off = d.offRoute || d.recalculating
        if (off && !wasOffRoute && tracker.inside) speak(PhraseAssembler.rerouting(), alert = true)
        wasOffRoute = off
        _state.value = _state.value.copy(drive = d, junction = junctionFor(d))
        updatePill()
    }

    private fun junctionFor(d: DriveState): org.privatenav.core.nav.JunctionModel? {
        if (!graph.settings.value.junctionView) return null
        val m = d.distanceToManeuverM ?: return null
        if (m > JUNCTION_M || d.lanes.size < 2) return null
        return org.privatenav.core.nav.junctionModel(
            d.lanes.map { it.directions }, d.lanes.map { it.active }, d.cue?.modifier?.name?.replace('_', ' '),
        )
    }

    /** From the Find sheet. Brightness and mirroring are the screen's job. */
    fun enterHud() {
        _state.value = _state.value.copy(hud = true, find = null)
    }

    fun exitHud() {
        _state.value = _state.value.copy(hud = false)
    }

    private fun updatePill() {
        val d = drive.drive.value
        val now = nowMs()
        // No hub (spec §7.8): no area to be outside of, nothing to reach; only rerouting is worth a pill.
        val hub = graph.hasHub()
        val pill = when {
            !hub -> if (d.offRoute || d.recalculating) Pill.REROUTING else null
            !tracker.inside && (d.offRoute) -> Pill.OFF_ROUTE_OUTSIDE
            !tracker.inside -> Pill.OUTSIDE_AREA
            d.offRoute || d.recalculating -> Pill.REROUTING
            !graph.serverHealth.reachable.value -> Pill.UNREACHABLE
            now < backInAreaUntil -> Pill.BACK_IN_AREA
            else -> null
        }
        _state.value = _state.value.copy(
            pill = if (pill == Pill.OUTSIDE_AREA && _state.value.prompt is Prompt.LeftArea) null else pill,
            reportVisible = hub && tracker.inside,
        )
    }

    // --- prompts ----------------------------------------------------------------------------------

    fun tick() {
        if (_state.value.find != null && nowMs() - findShownAt >= PROMPT_MS) closeFind()
        val d = drive.drive.value
        arbiter.tick(d.distanceToManeuverM, d.alongM)
        val shownAt = arbiter.shownAtMs
        _state.value = _state.value.copy(
            prompt = arbiter.current.value,
            promptSecondsLeft = shownAt?.let { (((PROMPT_MS - (nowMs() - it)) + 999) / 1000).toInt().coerceAtLeast(0) },
        )
        updatePill()
    }

    private var lastShown: Prompt? = null

    private fun onPromptShown(p: Prompt?) {
        if (p == null || p == lastShown) {
            lastShown = p
            return
        }
        lastShown = p
        when (p) {
            is Prompt.LeftArea -> speak(PhraseAssembler.leftArea(), alert = true)
            is Prompt.StillThere -> speak(PhraseAssembler.stillThere(p.report.type), alert = true)
            is Prompt.FasterRoute -> speak(PhraseAssembler.fasterRoute(), alert = true)
        }
    }

    fun answerStillThere(stillThere: Boolean) {
        val p = arbiter.current.value as? Prompt.StillThere ?: return
        arbiter.answer()
        tick()
        scope.launch {
            val hub = graph.hubFor(p.report.at) ?: return@launch
            try {
                hub.vote(p.report.id, stillThere)
                toast(graph.app.getString(if (stillThere) R.string.thanks_still_there else R.string.thanks_gone))
            } catch (e: CancellationException) {
                throw e
            } catch (_: HubException) {
                // Not retried.
            }
        }
    }

    fun switchRoute() {
        val p = arbiter.current.value as? Prompt.FasterRoute ?: return
        arbiter.answer()
        candidates.remove(p.route.id)?.let { drive.replace(it) }
        candidates.clear()
        tick()
        toast(graph.app.getString(R.string.switched))
    }

    fun keepRoute() {
        if (arbiter.current.value !is Prompt.FasterRoute) return
        arbiter.answer()
        candidates.clear()
        tick()
    }

    fun dismissLeftArea() {
        if (arbiter.current.value !is Prompt.LeftArea) return
        arbiter.answer()
        tick()
    }

    // --- find along the route -------------------------------------------------------------------

    /** Opens "Along the route"; it closes by itself after 10 s without a choice. */
    fun openFind() = showFind(FindUi.Menu)

    fun closeFind() {
        _state.value = _state.value.copy(find = null)
    }

    /** Fuel or charging ahead on the route, or parking near the end; from the trip's place tiles, on the phone. */
    fun findList(kind: org.privatenav.core.poi.PoiKind) {
        val places = graph.reportRepository.places.value
        val items = when (kind) {
            org.privatenav.core.poi.PoiKind.PARKING ->
                drive.remainingStops().lastOrNull()?.let { org.privatenav.core.poi.AlongRoute.parkingNear(it, places) } ?: emptyList()
            else -> {
                val line = drive.routeLine.value
                val along = drive.drive.value.alongM ?: 0.0
                if (line == null) emptyList() else org.privatenav.core.poi.AlongRoute.ahead(line, along, places, kind)
            }
        }
        showFind(FindUi.Results(kind, items, outside = !tracker.inside))
    }

    private fun showFind(f: FindUi) {
        findShownAt = nowMs()
        _state.value = _state.value.copy(find = f)
    }

    /**
     * Fuel or charging becomes the next stop; parking becomes the last stop. This is an ordinary route request with
     * the stops listed (What We Send); the route only changes once the new one is in hand.
     */
    /** Places added from Find this trip (or being added), so a double tap or a stale row adds a place once. */
    private val chosen = HashSet<org.privatenav.core.poi.Poi>()

    fun chooseStop(found: org.privatenav.core.poi.Found) {
        closeFind()
        val from = position ?: drive.drive.value.position ?: return
        if (!chosen.add(found.poi)) return
        val stops = drive.remainingStops()
        val parking = found.poi.kind == org.privatenav.core.poi.PoiKind.PARKING
        val newStops = if (parking) stops.dropLast(1) + found.poi.at else listOf(found.poi.at) + stops
        val name = found.poi.name ?: graph.app.getString(defaultPlaceName(found.poi.kind))
        scope.launch {
            val best = try {
                routes.routes(from, newStops).minByOrNull { it.durationS }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (best == null || ended) {
                chosen.remove(found.poi)
                if (!ended) toast(graph.app.getString(R.string.find_failed))
                return@launch
            }
            drive.replace(best)
            val place = org.privatenav.core.places.Place("find-${nowMs()}", name, null, found.poi.at, org.privatenav.core.places.PlaceKind.RECENT)
            val trip = graph.tripStops.value
            graph.tripStops.value = if (parking) {
                trip.dropLast(1) + place
            } else {
                // The stops still ahead are the last ones of the trip; the new stop goes before them.
                val at = (trip.size - stops.size).coerceIn(0, trip.size)
                trip.take(at) + place + trip.drop(at)
            }
            if (parking) _state.value = _state.value.copy(destinationName = name)
            toast(graph.app.getString(if (parking) R.string.find_parking_set else R.string.find_stop_added, name))
        }
    }

    // --- reports and rechecks ---------------------------------------------------------------------

    /** Every 180 s inside coverage while reachable: refresh reports along the rest of the route; maybe recheck. */
    suspend fun refreshAndRecheck() {
        if (ended) return
        val line = drive.routeLine.value ?: return
        val d = drive.drive.value
        val along = d.alongM ?: 0.0
        val remaining = line.slice(along, line.lengthM)
        val inside = tracker.inside
        val reachable = graph.serverHealth.reachable.value
        if (inside && reachable) graph.reportRepository.refreshForRoute(remaining)
        val reports = graph.reportRepository.reports.value
        graph.closures.value = closuresOn(remaining, reports)
        val onRoute = reports.filter { remaining.points.size >= 2 && remaining.project(it.at).offsetM <= 40.0 }
        val closures = onRoute.filter { it.type == ReportType.CLOSED }.map { it.id }.toSet()
        val crashes = onRoute.filter { it.type == ReportType.CRASH }.map { it.id }.toSet()
        val newClosure = (closures - seenClosures).isNotEmpty()
        val newCrash = (crashes - seenCrashes).isNotEmpty()
        seenClosures = seenClosures + closures
        seenCrashes = seenCrashes + crashes
        val slowM = slowMetersOn(remaining, graph.reportRepository.traffic.value)
        if (!recheck.shouldRecheck(newClosure, newCrash, slowM, inside, reachable)) return
        recheck.markChecked()
        val from = position ?: d.position ?: return
        val stops = drive.remainingStops().ifEmpty { return }
        val found = try {
            routes.routes(from, stops)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        val best = found.minByOrNull { it.durationS } ?: return
        val currentS = d.remainingS ?: return
        val counts = reportsOn(remaining, reports)
        val result = FasterRoute.evaluate(
            currentRemainingS = currentS,
            candidateS = best.durationS,
            currentClosures = counts[ReportType.CLOSED] ?: 0,
            candidateClosures = closuresOn(best.line, reports).size,
            currentCrashes = counts[ReportType.CRASH] ?: 0,
        ) ?: return
        val id = "r${nowMs()}"
        candidates[id] = best
        arbiter.offer(Prompt.FasterRoute(RouteChoice(id), result.first, result.second))
        tick()
    }

    // --- end ----------------------------------------------------------------------------------------

    fun toggleMute() = player.setMuted(!player.muted.value)

    /** Ends early: stops guidance, drops pending speeds, offers "Trip ended [Resume]" on the map. */
    fun end() {
        if (ended) return
        ended = true
        // Read the stops still ahead before stopping: once stopped, the engine no longer knows them.
        val remaining = drive.remainingStops()
        drive.stop()
        queue.tripEnded()
        player.stop()
        arbiter.clear()
        cameras.reset()
        graph.closures.value = emptyList()
        graph.reportRepository.beginTrip()
        val stops = graph.tripStops.value
        val left = stops.takeLast(remaining.size.coerceAtLeast(1)).ifEmpty { stops }
        graph.tripStops.value = left
        graph.endedTrip.value = left.takeIf { it.isNotEmpty() }
        onExit()
    }

    private fun arrive() {
        ended = true
        // Guidance, GPS and the foreground service stop now; only the arrival card stays.
        drive.stop()
        queue.tripEnded()
        arbiter.clear()
        graph.closures.value = emptyList()
        graph.tripStops.value = emptyList()
        graph.endedTrip.value = null
        graph.reportRepository.beginTrip()
        cameras.reset()
        _state.value = _state.value.copy(arrived = true, prompt = null, pill = null, camera = null, hud = false, find = null, junction = null)
    }

    /** "Save parking spot" on the arrival card: kept in an app-private file on this phone, never sent. */
    fun saveParking() {
        val at = position ?: drive.drive.value.position ?: return
        graph.saveParking(at)
        _state.value = _state.value.copy(parkingSaved = true)
        toast(graph.app.getString(R.string.parking_saved))
    }

    /** "Done" on the arrival card. */
    fun done() {
        onExit()
    }

    private fun speak(clips: List<String>, alert: Boolean) {
        val mode = graph.settings.value.voiceMode
        if (mode == VoiceMode.OFF || player.muted.value) return
        if (!alert && mode != VoiceMode.ALL) return
        // Every phrase from here is an alert or prompt: it waits for a turn instruction that is playing.
        player.playAlert(clips)
    }

    private fun toast(text: String) {
        toastJob?.cancel()
        _state.value = _state.value.copy(toast = text)
        toastJob = scope.launch {
            delay(TOAST_MS)
            _state.value = _state.value.copy(toast = null)
        }
    }

    override fun onCleared() {
        queue.tripEnded()
    }

    companion object {
        fun defaultPlaceName(kind: org.privatenav.core.poi.PoiKind): Int = when (kind) {
            org.privatenav.core.poi.PoiKind.FUEL -> R.string.find_fuel_station
            org.privatenav.core.poi.PoiKind.CHARGING -> R.string.find_charging_station
            else -> R.string.find_parking_place
        }

        const val PROMPT_MS = 10_000L
        const val JUNCTION_M = 800.0
        const val BACK_IN_AREA_MS = 4_000L
        const val TOAST_MS = 3_000L
    }
}
