package org.privatenav.core.reports

import org.privatenav.core.geo.Tile12
import kotlin.math.ceil
import kotlin.math.max
import kotlin.random.Random

/**
 * Privacy rule 3: reports are fetched by zoom-12 tile, the route's tiles plus random decoys nearby, shuffled,
 * so the set and order of requested tiles does not trace the route.
 */
object TilePlanner {
    const val MIN_DECOYS = 3
    const val MARGIN = 2

    fun decoyCount(routeTiles: Int): Int = max(MIN_DECOYS, ceil(routeTiles / 2.0).toInt())

    fun withDecoys(routeTiles: Set<Tile12>, random: Random): List<Tile12> {
        if (routeTiles.isEmpty()) return emptyList()
        val decoys = decoyCandidates(routeTiles, emptySet(), random).take(decoyCount(routeTiles.size))
        return (routeTiles.toList().sortedWith(compareBy({ it.x }, { it.y })) + decoys).shuffled(random)
    }

    /** Tiles near [routeTiles] (within [MARGIN]) that are neither route tiles nor in [exclude], in random order. */
    fun decoyCandidates(routeTiles: Set<Tile12>, exclude: Set<Tile12>, random: Random): List<Tile12> {
        if (routeTiles.isEmpty()) return emptyList()
        val minX = routeTiles.minOf { it.x } - MARGIN
        val maxX = routeTiles.maxOf { it.x } + MARGIN
        val minY = routeTiles.minOf { it.y } - MARGIN
        val maxY = routeTiles.maxOf { it.y } + MARGIN
        val candidates = ArrayList<Tile12>()
        for (x in minX..maxX) for (y in minY..maxY) {
            if (x !in 0 until Tile12.N || y !in 0 until Tile12.N) continue
            val t = Tile12(x, y)
            if (t !in routeTiles && t !in exclude) candidates += t
        }
        candidates.shuffle(random)
        return candidates
    }
}
