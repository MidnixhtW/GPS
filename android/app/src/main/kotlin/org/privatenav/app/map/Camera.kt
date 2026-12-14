package org.privatenav.app.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import com.stadiamaps.ferrostar.maplibreui.runtime.NavigationMapState
import org.privatenav.core.geo.Polyline
import com.stadiamaps.ferrostar.core.BoundingBox

/** Moves the camera to show the whole [line]. */
fun NavigationMapState.showWhole(line: Polyline?) {
    val pts = line?.points?.takeIf { it.size >= 2 } ?: return
    val box = BoundingBox(north = pts.maxOf { it.lat }, east = pts.maxOf { it.lon }, south = pts.minOf { it.lat }, west = pts.minOf { it.lon })
    showRouteOverview(box, PaddingValues(48.dp))
}
