package org.privatenav.app.ui.map

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import org.privatenav.app.R
import org.privatenav.app.location.LocationPermission
import org.privatenav.app.ui.components.Banner
import org.privatenav.app.ui.components.ReportButton
import org.privatenav.app.ui.components.MapChip
import org.privatenav.app.ui.components.ServerChip
import org.privatenav.app.ui.components.reportActions
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.hub.Report

/** Every screen with a map takes one. Production passes the MapLibre map; tests pass a plain Box. */
typealias MapSlot = @Composable (Modifier) -> Unit

@Composable
fun MapScreen(
    vm: MapViewModel,
    map: MapSlot,
    nowMinute: () -> Long,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    onWhatWeSend: () -> Unit,
    onReport: () -> Unit,
    onLocate: () -> Unit,
    onResume: () -> Unit,
    overlay: @Composable () -> Unit = {},
    reportHidden: Boolean = false,
    onScrim: (() -> Unit)? = null,
    onParkingDirections: (org.privatenav.core.places.Place) -> Unit = {},
    /** "Get the map" or "Check for updates" on a notice: opens Settings › Maps and starts it there. */
    onOpenMaps: () -> Unit = {},
) {
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.onPermission() }
    LaunchedEffect(Unit) { vm.onPermission() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { vm.followGps() }
    }
    MapContent(
        state = state,
        map = map,
        nowMinute = nowMinute(),
        onSearch = onSearch,
        onSettings = onSettings,
        onWhatWeSend = onWhatWeSend,
        onReport = onReport,
        onLocate = onLocate,
        onRetry = vm::retry,
        onOpenLocation = {
            if (!state.gpsOn) {
                context.startActivity(Intent(AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS))
            } else if (state.approximateOnly) {
                // Precise is a per-app switch; the app's settings page is where the user turns it on.
                context.startActivity(
                    Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null)),
                )
            } else {
                launcher.launch(LocationPermission.requestSet)
            }
        },
        onSelect = vm::select,
        onVote = vm::vote,
        onResume = onResume,
        onDismissEnded = vm::dismissTripEnded,
        overlay = overlay,
        reportHidden = reportHidden,
        onScrim = onScrim,
        onParking = vm::openParking,
        onCloseParking = vm::closeParking,
        onForgetParking = vm::forgetParking,
        onParkingDirections = { vm.parkingDirections()?.let(onParkingDirections) },
        onNoticeAction = { vm.dismissNotice(); onOpenMaps() },
        onNoticeDismiss = vm::dismissNotice,
    )
}

/** The migration card and the 60-day notice (design §13): one sentence, "Not now" and the action. */
@Composable
private fun NoticeCard(notice: MapNotice, onAction: () -> Unit, onDismiss: () -> Unit) {
    val p = LocalPnPalette.current
    val (text, region, action) = when (notice) {
        is MapNotice.Migration -> Triple(
            stringResource(R.string.notice_migration, notice.mapName), stringResource(R.string.notice_migration_region),
            stringResource(R.string.notice_get_map),
        )
        is MapNotice.Stale -> Triple(
            stringResource(R.string.notice_stale, notice.mapName, notice.month), stringResource(R.string.notice_stale_region),
            stringResource(R.string.maps_check_updates),
        )
    }
    Surface(
        color = p.surface,
        contentColor = p.onSurface,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).semantics { paneTitle = region },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = PnType.body)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.not_now), style = PnType.label)
                }
                if (notice is MapNotice.Migration) {
                    org.privatenav.app.ui.components.PrimaryButton(action, onAction)
                } else {
                    org.privatenav.app.ui.components.SecondaryButton(action, onAction)
                }
            }
        }
    }
}

@Composable
fun MapContent(
    state: MapUiState,
    map: MapSlot,
    nowMinute: Long,
    onSearch: () -> Unit = {},
    onSettings: () -> Unit = {},
    onWhatWeSend: () -> Unit = {},
    onReport: () -> Unit = {},
    onLocate: () -> Unit = {},
    onRetry: () -> Unit = {},
    onOpenLocation: () -> Unit = {},
    onSelect: (Report?) -> Unit = {},
    onVote: (Boolean) -> Unit = {},
    onResume: () -> Unit = {},
    onDismissEnded: () -> Unit = {},
    overlay: @Composable () -> Unit = {},
    reportHidden: Boolean = false,
    onScrim: (() -> Unit)? = null,
    onParking: () -> Unit = {},
    onCloseParking: () -> Unit = {},
    onForgetParking: () -> Unit = {},
    onParkingDirections: () -> Unit = {},
    /** A notice's action ("Get the map", "Check for updates") and its "Not now". */
    onNoticeAction: () -> Unit = {},
    onNoticeDismiss: () -> Unit = {},
) {
    val p = LocalPnPalette.current
    Box(Modifier.fillMaxSize()) {
        map(Modifier.fillMaxSize().reportActions(state.reports, onSelect))

        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchPill(onSearch, onSettings)
            // With a map installed the chip names it, and the hub when there is one (spec §7.8); else the v1 chip.
            val packName = state.packName
            if (packName != null) MapChip(packName, state.serverName.takeIf { state.hubConfigured }, onWhatWeSend)
            else state.serverName?.let { ServerChip(it, onWhatWeSend) }
            if (!state.reachable && state.serverName != null) {
                Banner(
                    title = stringResource(R.string.unreachable_title, state.serverName),
                    body = stringResource(R.string.unreachable_body),
                    action = stringResource(R.string.try_again),
                    onAction = onRetry,
                )
            }
            if (!state.hasLocation) {
                val body = if (state.approximateOnly && state.gpsOn) R.string.location_approximate else R.string.location_off
                Banner(body = stringResource(body), action = stringResource(R.string.open_settings), onAction = onOpenLocation)
            }
        }

        onScrim?.let { org.privatenav.app.ui.report.ReportScrim(it, Modifier.fillMaxSize()) }
        val spot = state.parkingSpot
        if (spot != null && state.parkingOpen) org.privatenav.app.ui.report.ReportScrim(onCloseParking, Modifier.fillMaxSize())
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            state.toast?.let { Toast(it) }
            // "Trip ended [Resume]" uses the bottom prompt spot (design §6); it disappears after 8 s.
            if (state.tripEnded) {
                Banner(
                    body = stringResource(R.string.trip_ended),
                    action = stringResource(R.string.resume),
                    onAction = onResume,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
            overlay()
            val selected = state.selected
            if (spot != null && state.parkingOpen) {
                ParkingSheet(spot, state.parkingNote, onForgetParking, onParkingDirections)
            } else if (selected != null) {
                ReportDetailsSheet(selected, nowMinute, own = selected.id in state.ownIds, onVote = onVote, onClose = { onSelect(null) })
            } else {
                state.notice?.let { NoticeCard(it, onNoticeAction, onNoticeDismiss) }
                if (spot != null) {
                    ParkingBadge(onParking, Modifier.align(Alignment.End).padding(horizontal = 12.dp))
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (state.hubConfigured && state.insideCoverage && !reportHidden) ReportButton(onReport) else Spacer(Modifier.size(72.dp))
                    Spacer(Modifier.weight(1f))
                    Surface(
                        onClick = onLocate,
                        shape = CircleShape,
                        color = p.surface,
                        contentColor = p.onSurface,
                        shadowElevation = 4.dp,
                        modifier = Modifier.size(56.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_locate), contentDescription = stringResource(R.string.locate_button))
                        }
                    }
                }
                Text(
                    stringResource(R.string.osm_credit),
                    style = PnType.label.copy(fontSize = PnType.label.fontSize * 0.85f),
                    color = p.onSurface2,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun SearchPill(onSearch: () -> Unit, onSettings: () -> Unit) {
    val p = LocalPnPalette.current
    val hint = stringResource(R.string.where_to)
    Surface(
        shape = RoundedCornerShape(50),
        color = p.surface,
        contentColor = p.onSurface,
        shadowElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onSearch, color = p.surface, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_search), contentDescription = null, tint = p.onSurface2)
                    Text(hint, style = PnType.body, color = p.onSurface2, modifier = Modifier.padding(start = 12.dp))
                }
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(56.dp)) {
                Icon(painterResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.settings_button))
            }
        }
    }
}

@Composable
fun Toast(text: String, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    Surface(
        color = p.onSurface,
        contentColor = p.surface,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.padding(12.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(text, style = PnType.body, modifier = Modifier.padding(16.dp))
    }
}
