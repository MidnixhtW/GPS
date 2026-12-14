package org.privatenav.app.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.stadiamaps.ferrostar.composeui.runtime.KeepScreenOnDisposableEffect
import org.privatenav.app.R
import org.privatenav.app.ui.components.PrimaryButton
import org.privatenav.app.ui.components.PromptCard
import org.privatenav.app.ui.components.ReportButton
import org.privatenav.app.ui.map.MapSlot
import org.privatenav.app.ui.map.Toast
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.nav.Prompt

@Composable
fun NavigationScreen(
    vm: NavigationViewModel,
    map: MapSlot,
    nowMs: () -> Long,
    onReport: () -> Unit,
    onOverview: () -> Unit,
    reportOverlay: @Composable () -> Unit = {},
    reportHidden: Boolean = false,
    onScrim: (() -> Unit)? = null,
) {
    val s by vm.state.collectAsState()
    KeepScreenOnDisposableEffect()
    NavContent(
        reducedMotion = org.privatenav.app.ui.components.LocalReducedMotion.current,
        s = s,
        map = map,
        nowMs = nowMs(),
        onEnd = vm::end,
        onOverview = onOverview,
        onToggleMute = vm::toggleMute,
        onReport = onReport,
        onPromptLeft = {
            when (s.prompt) {
                is Prompt.StillThere -> vm.answerStillThere(false)
                is Prompt.FasterRoute -> vm.keepRoute()
                else -> Unit
            }
        },
        onPromptRight = {
            when (s.prompt) {
                is Prompt.StillThere -> vm.answerStillThere(true)
                is Prompt.FasterRoute -> vm.switchRoute()
                is Prompt.LeftArea -> vm.dismissLeftArea()
                null -> Unit
            }
        },
        onDone = vm::done,
        onSaveParking = vm::saveParking,
        onFind = vm::openFind,
        onFindKind = vm::findList,
        onFindChoose = vm::chooseStop,
        onFindBack = vm::openFind,
        onFindClose = vm::closeFind,
        onHud = vm::enterHud,
        onExitHud = vm::exitHud,
        reportOverlay = reportOverlay,
        reportHidden = reportHidden,
        onScrim = onScrim,
    )
}

@Composable
fun pillText(pill: Pill, serverName: String): String = when (pill) {
    Pill.OUTSIDE_AREA -> stringResource(R.string.pill_outside)
    Pill.BACK_IN_AREA -> stringResource(R.string.back_in_area, serverName)
    Pill.UNREACHABLE -> stringResource(R.string.pill_unreachable, serverName)
    Pill.OFF_ROUTE_OUTSIDE -> stringResource(R.string.off_route_outside)
    Pill.REROUTING -> stringResource(R.string.rerouting)
}

@Composable
fun NavContent(
    s: NavUi,
    map: MapSlot,
    nowMs: Long,
    onEnd: () -> Unit = {},
    onOverview: () -> Unit = {},
    onToggleMute: () -> Unit = {},
    onReport: () -> Unit = {},
    onPromptLeft: () -> Unit = {},
    onPromptRight: () -> Unit = {},
    onDone: () -> Unit = {},
    onSaveParking: () -> Unit = {},
    onFind: () -> Unit = {},
    onFindKind: (org.privatenav.core.poi.PoiKind) -> Unit = {},
    onFindChoose: (org.privatenav.core.poi.Found) -> Unit = {},
    onFindBack: () -> Unit = {},
    onFindClose: () -> Unit = {},
    onHud: () -> Unit = {},
    onExitHud: () -> Unit = {},
    reducedMotion: Boolean = false,
    reportOverlay: @Composable () -> Unit = {},
    reportHidden: Boolean = false,
    onScrim: (() -> Unit)? = null,
) = org.privatenav.app.ui.components.CappedFontScale {
    val p = LocalPnPalette.current
    val name = s.serverName ?: ""
    Box(Modifier.fillMaxSize().semantics { isTraversalGroup = true }) {
        if (s.hud && !s.arrived) {
            HudScreen(s, onExitHud)
            return@Box
        }
        map(Modifier.fillMaxSize())
        if (s.arrived) {
            Surface(
                color = p.surface,
                contentColor = p.onSurface,
                shape = RoundedCornerShape(28.dp),
                shadowElevation = 10.dp,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).fillMaxWidth(),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.arrived), style = PnType.label, color = p.guide)
                    s.destinationName?.let { Text(it, style = PnType.title, modifier = Modifier.semantics { heading() }) }
                    Text(stringResource(R.string.you_arrived), style = PnType.driveL)
                    Text(stringResource(R.string.no_record), style = PnType.body)
                    PrimaryButton(stringResource(R.string.done), onDone, Modifier.heightIn(min = 64.dp))
                    if (!s.parkingSaved) {
                        org.privatenav.app.ui.components.SecondaryButton(stringResource(R.string.save_parking), onSaveParking, Modifier.heightIn(min = 64.dp))
                    }
                }
            }
            s.toast?.let { Toast(it, Modifier.align(Alignment.TopCenter).statusBarsPadding()) }
            return@Box
        }
        onScrim?.let { org.privatenav.app.ui.report.ReportScrim(it, Modifier.fillMaxSize()) }
        val find = s.find
        if (find != null) {
            // "Along the route" takes the bottom like the report sheet; tapping the map behind it closes it.
            org.privatenav.app.ui.report.ReportScrim(onFindClose, Modifier.fillMaxSize())
            FindSheet(
                find, s.units, name, onFindKind, onFindChoose, onHud, onFindBack, onFindClose,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
            )
        }
        // Bottom: speed, Report, then the one prompt spot: a driving prompt (Still there?, Faster route, Left
        // area) takes the trip bar's place, near the hand (design §4, §9 fix 4). Drawn before the top so the
        // turn sign stays above any sheet. TalkBack order: turn sign, prompt, trip bar, Report, speed.
        if (find == null) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            reportOverlay()
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Bottom) {
                Box(Modifier.semantics { traversalIndex = 4f }) {
                    org.privatenav.app.ui.nav.SpeedCluster(s.drive.speedKmh, s.drive.limitKmh, s.units, s.overspeed)
                }
                Spacer(Modifier.weight(1f))
                if (!reportHidden) {
                    Box(Modifier.padding(end = 12.dp).semantics { traversalIndex = 3f }) {
                        org.privatenav.app.ui.components.FindButton(onFind)
                    }
                }
                if (s.reportVisible && !reportHidden) {
                    Box(Modifier.semantics { traversalIndex = 3f }) { ReportButton(onReport, driving = true) }
                }
            }
            val prompt = s.prompt
            if (prompt != null) {
                PromptCard(
                    prompt, s.promptSecondsLeft, reducedMotion, name, onPromptLeft, onPromptRight,
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { traversalIndex = 1f },
                )
            } else {
                TripBar(
                    s.drive.remainingS, s.drive.remainingM, s.units, nowMs, s.muted, onEnd, onOverview, onToggleMute,
                    Modifier.semantics { traversalIndex = 2f },
                )
            }
        }
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp).semantics { traversalIndex = 0f },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TurnSign(s.drive, s.units, lanes = s.junction == null)
            s.junction?.let { JunctionView(it) }
            s.camera?.let { CameraSign(it, s.units) }
            s.pill?.let { pill ->
                Surface(
                    color = p.onSurface,
                    contentColor = p.surface,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.align(Alignment.CenterHorizontally).semantics { liveRegion = LiveRegionMode.Polite },
                ) { Text(pillText(pill, name), style = PnType.label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
            }
            s.toast?.let { Toast(it) }
        }
    }
}
