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

fun trafficLines(segments: List<Segment>, speeds: List<TileSpeed>): List<TrafficLine> {
    val byId = segments.associateBy { it.id }
    return speeds.mapNotNull { s ->
        val seg = byId[SegmentId(s.wayId, s.index)] ?: return@mapNotNull null
        TrafficClassifier.level(seg.roadClass, s.speedKmh)?.let { TrafficLine(seg.line, it) }
    }
}
