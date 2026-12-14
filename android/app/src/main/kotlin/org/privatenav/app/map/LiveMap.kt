package org.privatenav.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState
import org.maplibre.compose.style.BaseStyle
import org.privatenav.app.AppGraph
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.LatLng
import org.privatenav.core.services.MapSource
import org.privatenav.core.services.chooseMap
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.speeds.TrafficLine

/**
 * The production map: with any pack installed, a pack's own style (the one under the camera center, else the last
 * one shown; no network); with none, the style of the server for the current position (the primary when outside
 * every area or before the first fix). Recolored at night; drawn by [PrivateNavMap]. The area outside the pack, or outside all saved servers, is shaded and labelled.
 */
@Composable
fun LiveMap(
    graph: AppGraph,
    mapState: NavigationMapState,
    uiState: NavigationUiState?,
    modifier: Modifier = Modifier,
    reports: List<Report> = emptyList(),
    traffic: List<TrafficLine> = emptyList(),
    route: Polyline? = null,
    alternatives: List<Polyline> = emptyList(),
    onReportTap: (Report) -> Unit = {},
    onViewport: (BBox) -> Unit = {},
    parking: org.privatenav.core.geo.LatLng? = null,
    onParkingTap: () -> Unit = {},
) {
    graph.installMapHttp() // idempotent; must run before the first MapLibre request
    val registry by graph.serverRepository.registry.collectAsState()
    val serving by graph.serving.collectAsState()
    val packs by graph.packManager.registry.collectAsState()
    val settings by graph.settings.collectAsState()
    val here by graph.gps.fixes.collectAsState()
    // Spec §7.3: the pack under the camera center (reported, debounced, by the map), the position until then.
    var camera by remember { mutableStateOf<LatLng?>(null) }
    val center = camera ?: here
    val dark = LocalPnPalette.current.dark
    val server = serving ?: registry.servingAt(null)
    val source = remember(packs, center, settings.lastPackId, server) { chooseMap(packs, center, settings.lastPackId, server) }
    val style by produceState<BaseStyle?>(null, source, dark) {
        value = try {
            when (source) {
                is MapSource.Local -> graph.mapStyles.loadLocal(source.pack, dark)
                is MapSource.Remote -> graph.mapStyles.load(source.styleUrl, dark)
                MapSource.None -> null
            }
        } catch (_: java.io.IOException) {
            null
        }
    }
    LaunchedEffect(source) {
        val id = (source as? MapSource.Local)?.pack?.id ?: return@LaunchedEffect
        if (graph.settings.value.lastPackId != id) graph.settingsStore.update { it.copy(lastPackId = id) }
    }
    val outside: Coverage? = when (source) {
        is MapSource.Local -> remember(source.pack) { Coverage.parse(source.pack.manifest.coverage) }
        else -> registry.coverage
    }
    val context = LocalContext.current
    val outsideLabel = MapStyleLoader.outsideLabel(context, source, server?.info?.name)
    PrivateNavMap(
        style = style,
        uiState = uiState,
        mapState = mapState,
        reports = reports,
        traffic = traffic,
        outside = outside,
        outsideLabel = outsideLabel,
        route = route,
        alternatives = alternatives,
        onReportTap = onReportTap,
        onViewport = { b -> camera = b.center; onViewport(b) },
        modifier = modifier,
        parking = parking,
        onParkingTap = onParkingTap,
    )
}
