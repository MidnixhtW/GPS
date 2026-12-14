package org.privatenav.core.pack

import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.LatLng
import java.time.Instant

/**
 * The installed packs, for "which pack draws this spot" and "which pack can route this trip" (spec §7.3). The map
 * uses a pack's `coverage`; routing uses its `routing_area` (coverage plus the buffer the tiles were cut with).
 * Where packs overlap, the newest `built_at` wins.
 */
class PackRegistry(val packs: List<InstalledPack>) {
    private class Areas(val pack: InstalledPack, val coverage: Coverage, val routing: Coverage, val builtAt: Instant)

    private val areas: List<Areas> = packs.mapNotNull { p ->
        val cov = Coverage.parse(p.manifest.coverage) ?: return@mapNotNull null
        val routing = Coverage.parse(p.manifest.routingArea) ?: return@mapNotNull null
        val built = runCatching { Instant.parse(p.manifest.builtAt) }.getOrNull() ?: return@mapNotNull null
        Areas(p, cov, routing, built)
    }.sortedByDescending { it.builtAt }

    val isEmpty: Boolean get() = areas.isEmpty()

    /** The pack whose coverage holds [p]; the newest when several do. */
    fun packAt(p: LatLng): InstalledPack? = areas.firstOrNull { it.coverage.contains(p) }?.pack

    /** One pack whose routing area holds every point (origin, stops, destination); null when none does. */
    fun packForTrip(points: List<LatLng>): InstalledPack? {
        if (points.isEmpty()) return null
        return areas.firstOrNull { a -> points.all { a.routing.contains(it) } }?.pack
    }

    fun covers(p: LatLng): Boolean = packAt(p) != null

    companion object {
        val EMPTY: PackRegistry = PackRegistry(emptyList())
    }
}
