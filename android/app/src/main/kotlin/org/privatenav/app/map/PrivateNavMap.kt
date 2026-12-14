package org.privatenav.app.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stadiamaps.ferrostar.core.NavigationUiState
import com.stadiamaps.ferrostar.maplibreui.NavigationMapView
import com.stadiamaps.ferrostar.maplibreui.routeline.RouteOverlayBuilder
import com.stadiamaps.ferrostar.maplibreui.routeline.BorderedPolyline
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapNotNull
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapOptions
import org.maplibre.compose.map.OrnamentOptions
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.ClickResult
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.core.geo.BBox
import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportType
import uniffi.ferrostar.GeographicCoordinate

/**
 * The MapLibre map (via Ferrostar's NavigationMapView: route line while navigating, puck, camera) with
 * our layers on top: alternatives and the planned route, traffic, the area outside coverage, and reports.
 * Compass and scale bar are off; OSM attribution is drawn by the screen.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun PrivateNavMap(
    style: BaseStyle?,
    uiState: NavigationUiState?,
    mapState: NavigationMapState,
    reports: List<Report>,
    traffic: List<org.privatenav.core.speeds.TrafficLine>,
    outside: Coverage?,
    route: Polyline?,
    alternatives: List<Polyline>,
    onReportTap: (Report) -> Unit,
    onViewport: (BBox) -> Unit,
    modifier: Modifier = Modifier,
    parking: org.privatenav.core.geo.LatLng? = null,
    onParkingTap: () -> Unit = {},
    /** Text along the coverage edge ("Outside your Georgia map"); none when null. */
    outsideLabel: String? = null,
) {
    val p = LocalPnPalette.current
    if (style == null) {
        Box(modifier.background(p.surface2))
        return
    }
    val state = uiState ?: NavigationUiState.empty()
    val navigating = state.routeGeometry != null

    LaunchedEffect(mapState.cameraState) {
        snapshotFlow { mapState.cameraState.position }
            .debounce(300)
            .mapNotNull { mapState.cameraState.projection?.queryVisibleBoundingBox() }
            .collect { b -> onViewport(BBox(b.west, b.south, b.east, b.north)) }
    }

    Box(modifier) {
        NavigationMapView(
            baseStyle = style,
            navigationMapState = mapState,
            uiState = state,
            mapOptions = MapOptions(ornamentOptions = OrnamentOptions.AllDisabled),
            routeOverlayBuilder = RouteOverlayBuilder(navigationPath = { ui ->
                ui.routeGeometry?.let { BorderedPolyline(points = it, color = p.route, borderColor = p.routeCasing, idPrefix = "pn-route") }
            }),
        ) {
            if (outside != null) {
                val src = rememberGeoJsonSource(GeoJsonData.JsonString(MapGeoJson.outside(outside)))
                FillLayer(
                    id = "pn-outside",
                    source = src,
                    filter = feature["kind"].asString() eq const("outside"),
                    color = const(p.onSurface),
                    opacity = const(0.09f),
                )
                LineLayer(
                    id = "pn-outside-edge",
                    source = src,
                    filter = feature["kind"].asString() eq const("edge"),
                    color = const(p.onSurface2),
                    width = const(1.5.dp),
                    dasharray = const(listOf(3, 3)),
                )
                if (outsideLabel != null) {
                    SymbolLayer(
                        id = "pn-outside-label",
                        source = src,
                        filter = feature["kind"].asString() eq const("edge"),
                        placement = const(org.maplibre.compose.expressions.value.SymbolPlacement.Line),
                        textField = org.maplibre.compose.expressions.dsl.format(org.maplibre.compose.expressions.dsl.span(const(outsideLabel))),
                        textFont = const(listOf("Noto Sans Regular")),
                        textSize = const(12.sp),
                        textColor = const(p.onSurface2),
                        textHaloColor = const(p.surface),
                        textHaloWidth = const(1.dp),
                    )
                }
            }
            if (!navigating) {
                if (alternatives.isNotEmpty()) {
                    val alt = rememberGeoJsonSource(GeoJsonData.JsonString(MapGeoJson.lines(alternatives)))
                    LineLayer(
                        id = "pn-alternatives", source = alt, color = const(p.routeAlt), width = const(7.dp),
                        cap = const(LineCap.Round), join = const(LineJoin.Round),
                    )
                }
                if (route != null && route.points.size >= 2) {
                    BorderedPolyline(
                        points = route.points.map { GeographicCoordinate(it.lat, it.lon) },
                        idPrefix = "pn-planned",
                        color = p.route,
                        borderColor = p.routeCasing,
                    )
                }
            }
            if (traffic.isNotEmpty()) {
                val src = rememberGeoJsonSource(GeoJsonData.JsonString(MapGeoJson.traffic(traffic)))
                LineLayer(
                    id = "pn-traffic-slow", source = src, filter = feature["level"].asString() eq const("slow"),
                    color = const(p.slow), width = const(4.dp), cap = const(LineCap.Round),
                )
                LineLayer(
                    id = "pn-traffic-jam", source = src, filter = feature["level"].asString() eq const("jam"),
                    color = const(p.jam), width = const(4.dp), dasharray = const(listOf(2, 1.5)),
                )
            }
            if (parking != null) {
                val src = rememberGeoJsonSource(GeoJsonData.JsonString(MapGeoJson.parking(parking)))
                SymbolLayer(
                    id = "pn-parking",
                    source = src,
                    iconImage = image(painterResource(R.drawable.ic_map_parking), DpSize(48.dp, 48.dp)),
                    iconAllowOverlap = const(true),
                    onClick = { onParkingTap(); ClickResult.Consume },
                )
            }
            if (reports.isNotEmpty()) {
                val byId = reports.associateBy { it.id }
                val src = rememberGeoJsonSource(GeoJsonData.JsonString(MapGeoJson.reports(reports)))
                // 48 dp icons (30 dp badge + transparent margin): the symbol hit test covers 48 dp.
                val size = DpSize(48.dp, 48.dp)
                val icons = ReportType.entries.map { t -> case(t.name.lowercase(), image(painterResource(org.privatenav.app.ui.components.mapBadgeRes(t, p.dark)), size)) }
                SymbolLayer(
                    id = "pn-reports",
                    source = src,
                    iconImage = switch(feature["type"].asString(), *icons.toTypedArray(), fallback = image(painterResource(org.privatenav.app.ui.components.mapBadgeRes(ReportType.HAZARD, p.dark)), size)),
                    iconAllowOverlap = const(true),
                    onClick = { features ->
                        val id = features.firstNotNullOfOrNull { f -> f.properties?.get("id")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } }
                        val r = id?.let(byId::get)
                        if (r != null) { onReportTap(r); ClickResult.Consume } else ClickResult.Pass
                    },
                )
            }
        }
    }
}
