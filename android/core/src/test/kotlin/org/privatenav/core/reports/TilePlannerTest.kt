package org.privatenav.core.reports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.Tile12
import kotlin.random.Random

class TilePlannerTest {
    @Test fun decoysAtLeastThree() {
        val t = TilePlanner.withDecoys(setOf(Tile12(100, 100)), Random(1))
        assertEquals(4, t.size); assertTrue(Tile12(100, 100) in t); assertEquals(4, t.toSet().size)
    }

    @Test fun decoysHalfOfRoute() {
        val route = (0 until 10).map { Tile12(100 + it, 100) }.toSet()
        val t = TilePlanner.withDecoys(route, Random(2))
        assertEquals(15, t.size); assertEquals(15, t.toSet().size)
        assertTrue(t.containsAll(route))
        assertTrue(t.filterNot { it in route }.all { it.x in 98..111 && it.y in 98..102 })
    }

    @Test fun decoysShuffled() {
        val route = (0 until 4).map { Tile12(100 + it, 100) }.toSet()
        val firsts = (0 until 10).map { seed -> TilePlanner.withDecoys(route, Random(seed)).first() }
        assertTrue(firsts.any { it !in route })
    }
}
