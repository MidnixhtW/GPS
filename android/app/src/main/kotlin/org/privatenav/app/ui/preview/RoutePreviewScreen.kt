package org.privatenav.app.ui.preview

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.location.LocationAccess
import org.privatenav.app.location.LocationPermission
import org.privatenav.app.ui.components.Banner
import org.privatenav.app.ui.components.RouteCard
import org.privatenav.app.ui.map.MapSlot
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.routing.ValhallaOptions
import org.privatenav.core.settings.Units

@Composable
fun RoutePreviewScreen(
    vm: RoutePreviewViewModel,
    map: MapSlot,
    onBack: () -> Unit,
    onAddStop: () -> Unit,
    onAddServer: () -> Unit,
    onOpenMaps: () -> Unit = {},
) {
    val p = LocalPnPalette.current
    val s by vm.state.collectAsState()
    val name = vm.serverName ?: ""
    val units by vm.units.collectAsState()
    var optionsOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.start() }

    Surface(color = p.surface, contentColor = p.onSurface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Column(Modifier.statusBarsPadding().padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back))
                        }
                        Text(s.stops.last().name, style = PnType.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { optionsOpen = true }, modifier = Modifier.size(48.dp)) {
                            Icon(painterResource(R.drawable.ic_tune), contentDescription = stringResource(R.string.route_options))
                        }
                    }
                    if (s.stops.size > 1) {
                        s.stops.forEachIndexed { i, stop ->
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${i + 1}. ${stop.name}", style = PnType.body, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp))
                                IconButton(onClick = { vm.moveStop(i, i - 1) }, enabled = i > 0, modifier = Modifier.size(48.dp)) {
                                    Icon(painterResource(R.drawable.ic_up), contentDescription = stringResource(R.string.move_up, stop.name))
                                }
                                IconButton(onClick = { vm.moveStop(i, i + 1) }, enabled = i < s.stops.lastIndex, modifier = Modifier.size(48.dp)) {
                                    Icon(painterResource(R.drawable.ic_down), contentDescription = stringResource(R.string.move_down, stop.name))
                                }
                                IconButton(onClick = { vm.removeStop(i) }, modifier = Modifier.size(48.dp)) {
                                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.remove_stop, stop.name))
                                }
                            }
                        }
                    }
                    if (s.stops.size < ValhallaOptions.MAX_STOPS) {
                        TextButton(onClick = { vm.requestStop(); onAddStop() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(painterResource(R.drawable.ic_add), contentDescription = null)
                            Text(stringResource(R.string.add_stop), style = PnType.body, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                map(Modifier.fillMaxWidth().weight(1f))
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (s.loading) {
                        Text(stringResource(R.string.finding_route), style = PnType.body)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    s.error?.let { e ->
                        val text = when (e) {
                            PreviewError.SERVER_DIDNT_ANSWER ->
                                if (name.isBlank()) stringResource(R.string.route_error_server_unnamed) else stringResource(R.string.route_error_server, name)
                            PreviewError.MAP_CANT_ROUTE ->
                                s.outsideMapsName?.let { stringResource(R.string.route_error_map, it) } ?: stringResource(R.string.route_error_map_unnamed)
                            PreviewError.ENGINE_UNAVAILABLE -> stringResource(R.string.route_error_engine)
                            PreviewError.LOCAL_FAILED ->
                                s.outsideMapsName?.let { stringResource(R.string.route_error_local, it) } ?: stringResource(R.string.route_error_local_unnamed)
                            PreviewError.NO_ROUTE -> stringResource(R.string.route_error_none)
                            PreviewError.OUTSIDE_MAPS -> when {
                                s.outsideMapsName == null -> stringResource(R.string.route_outside_maps_unnamed)
                                units == Units.KILOMETERS -> stringResource(R.string.route_outside_maps_km, s.outsideMapsName!!)
                                else -> stringResource(R.string.route_outside_maps_mi, s.outsideMapsName!!)
                            }
                            PreviewError.NO_LOCATION ->
                                if (LocationPermission.access(LocalContext.current) == LocationAccess.APPROXIMATE) {
                                    stringResource(R.string.route_error_approximate)
                                } else {
                                    stringResource(R.string.route_error_location)
                                }
                        }
                        when (e) {
                            PreviewError.MAP_CANT_ROUTE -> Banner(body = text, action = stringResource(R.string.open_maps), onAction = onOpenMaps)
                            PreviewError.NO_ROUTE, PreviewError.OUTSIDE_MAPS, PreviewError.ENGINE_UNAVAILABLE -> Banner(body = text, action = null, onAction = vm::load)
                            else -> Banner(body = text, action = stringResource(R.string.try_again), onAction = vm::load)
                        }
                        // Only by tap, and only after its disclosure: a trip the maps hold never goes to a server alone.
                        val server = s.serverInstead
                        if (server != null && !s.serverDisclosure) {
                            TextButton(onClick = vm::askServerInstead, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.route_server_instead, server), style = PnType.body)
                            }
                        }
                        if (server != null && s.serverDisclosure) {
                            Banner(
                                title = stringResource(R.string.route_server_title, server),
                                body = stringResource(R.string.route_server_sees, server),
                                action = stringResource(R.string.route_server_confirm, server),
                                onAction = vm::confirmServerInstead,
                            )
                            TextButton(onClick = vm::cancelServerInstead, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.cancel), style = PnType.body)
                            }
                        }
                    }
                    if (s.outside) {
                        Banner(
                            title = stringResource(R.string.route_outside_title, s.outsideOf ?: name),
                            body = stringResource(if (s.outsideLocal) R.string.route_outside_body_local else R.string.route_outside_body),
                            action = stringResource(R.string.add_another_server),
                            onAction = onAddServer,
                        )
                    }
                    s.cards.forEachIndexed { i, card -> RouteCard(card, i == s.selected, { vm.select(i) }) }
                    if (s.cards.isNotEmpty()) {
                        Button(onClick = vm::go, modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)) {
                            Text(stringResource(R.string.go), style = PnType.driveL)
                        }
                    }
                }
            }
            if (optionsOpen) {
                // System back closes the sheet first; the preview and its added stops stay (audit R4, H3).
                BackHandler { optionsOpen = false }
                // Scrim: dims the preview behind the sheet; a tap on it closes the sheet like Done.
                Box(
                    Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.32f))
                        .pointerInput(Unit) { detectTapGestures { optionsOpen = false } }
                        .clearAndSetSemantics { testTag = "options-scrim" },
                )
                Box(Modifier.align(Alignment.BottomCenter).semantics { liveRegion = LiveRegionMode.Polite }) {
                    RouteOptionsSheet(s.options, vm::setOptions) { optionsOpen = false }
                }
            }
        }
    }
}
