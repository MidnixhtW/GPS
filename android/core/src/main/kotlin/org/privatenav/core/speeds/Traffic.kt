package org.privatenav.core.speeds

import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.TileSpeed

enum class TrafficLevel { SLOW, JAM }

object TrafficClassifier {
    val freeFlowKmh: Map<String, Int> = mapOf(
        "motorway" to 100, "trunk" to 90, "primary" to 70, "secondary" to 60,
        "tertiary" to 50, "unclassified" to 45, "residential" to 35,
    )
    const val OTHER_KMH = 25

    fun level(roadClass: String, speedKmh: Int): TrafficLevel? {
        val ratio = speedKmh.toDouble() / (freeFlowKmh[roadClass] ?: OTHER_KMH)
        return when {
            ratio < 0.4 -> TrafficLevel.JAM
            ratio < 0.7 -> TrafficLevel.SLOW
            else -> null
        }
    }
}

data class TrafficLine(val line: Polyline, val level: TrafficLevel)

/**
 * Joins published speeds to segments: a keyed segment (a pack, or a v2 bundle's tiles) by key only; a segment without
 * a key (an old full server's tiles) by `(way_id, index)`. A keyed segment never matches by `(way_id, index)`: those
 * numbers change between builds, so a v1 hub's rows would land on the wrong road (spec §6.4 option C). The sentinel
 * `(0, 0)` a v2 hub gives pack-only rows never matches.
 */
fun trafficLines(segments: List<Segment>, speeds: List<TileSpeed>): List<TrafficLine> {
    val byKey = segments.filter { it.key != null }.associateBy { it.key }
    val byId = segments.associateBy { it.id }
    return speeds.mapNotNull { s ->
        val seg = when {
            s.segment != null && byKey[s.segment] != null -> byKey[s.segment]
            // Way 0 / index 0 is a v2 hub's sentinel for a pack-only row (it has a key; the numbers are for v1.1 apps).
            s.wayId != null && s.index != null && !(s.wayId == 0L && s.index == 0) ->
                byId[SegmentId(s.wayId, s.index)]?.takeIf { it.key == null }
            else -> null
        } ?: return@mapNotNull null
        TrafficClassifier.level(seg.roadClass, s.speedKmh)?.let { TrafficLine(seg.line, it) }
    }
}

/**
 * Metres of slow or jammed traffic lying on [route]: a traffic line counts when its middle is within
 * [maxOffsetM] of the route. Feeds the faster-route recheck ("≥ 500 m more slow traffic").
 */
fun slowMetersOn(route: Polyline, lines: List<TrafficLine>, maxOffsetM: Double = 30.0): Double {
    if (route.points.size < 2) return 0.0
    return lines.sumOf { t ->
        val mid = t.line.pointAt(t.line.lengthM / 2)
        if (route.project(mid).offsetM <= maxOffsetM) t.line.lengthM else 0.0
    }
}
