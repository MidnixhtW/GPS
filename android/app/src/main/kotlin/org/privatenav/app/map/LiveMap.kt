package org.privatenav.app.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState
import org.maplibre.compose.style.BaseStyle
import org.privatenav.app.AppGraph
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.speeds.TrafficLine

/**
 * The production map: loads the style of the server for the current position (the primary when outside
 * every area or before the first fix), recolored at night, and draws [PrivateNavMap]. The area outside
 * all saved servers is shaded.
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
    val dark = LocalPnPalette.current.dark
    val styleUrl = (serving ?: registry.primary)?.info?.services?.tiles
    val style by produceState<BaseStyle?>(null, styleUrl, dark) {
        value = styleUrl?.let {
            try {
                graph.mapStyles.load(it, dark)
            } catch (_: java.io.IOException) {
                null
            }
        }
    }
    PrivateNavMap(
        style = style,
        uiState = uiState,
        mapState = mapState,
        reports = reports,
        traffic = traffic,
        outside = registry.coverage,
        route = route,
        alternatives = alternatives,
        onReportTap = onReportTap,
        onViewport = onViewport,
        modifier = modifier,
        parking = parking,
        onParkingTap = onParkingTap,
    )
}
