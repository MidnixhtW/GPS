package org.privatenav.core.nav

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.Coverage
import org.privatenav.core.geo.LatLng
import org.privatenav.core.geo.Polyline
import org.privatenav.core.hub.Report
import org.privatenav.core.hub.ReportSource
import org.privatenav.core.hub.ReportType

class CoverageTrackerTest {
    private val square = Coverage.parse(Json.parseToJsonElement("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}""").jsonObject)!!
    private val inside = LatLng(0.5, 0.5)
    private val outside = LatLng(2.0, 2.0)

    @Test fun coverageNeedsThreeFixes() {
        val t = CoverageTracker(square)
        assertNull(t.update(inside)); assertNull(t.update(outside)); assertNull(t.update(outside))
        assertEquals(CoverageEvent.LEFT, t.update(outside)); assertNull(t.update(outside)); assertFalse(t.inside)
    }

    @Test fun coverageReturn() {
        val t = CoverageTracker(square)
        t.update(inside); repeat(3) { t.update(outside) }
        assertNull(t.update(inside)); assertNull(t.update(inside)); assertEquals(CoverageEvent.RETURNED, t.update(inside))
    }

    @Test fun flickerDoesNotFlip() {
        val t = CoverageTracker(square)
        t.update(inside); t.update(outside); t.update(outside); t.update(inside); t.update(outside); t.update(outside)
        assertTrue(t.inside)
    }

    @Test fun startsOnFirstFixSide() {
        val t = CoverageTracker(square)
        assertNull(t.update(outside)); assertFalse(t.inside)
    }
}

class StillThereTest {
    private val route = Polyline(listOf(LatLng(33.749, -84.40), LatLng(33.749, -84.37)))
    private fun r(id: String, aheadM: Double, offM: Double = 10.0, src: ReportSource = ReportSource.USER): Report {
        val p = route.pointAt(1_000.0 + aheadM)
        return Report(id, ReportType.CRASH, p.lat + offM / 111_195.0, p.lon, src, 0, 0)
    }

    @Test fun stillThereAhead() {
        assertEquals("a", StillThere.candidate(route, 1_000.0, listOf(r("a", 400.0)), emptySet(), emptySet())!!.first.id)
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", 500.0)), emptySet(), emptySet()))
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", -50.0)), emptySet(), emptySet()))
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", 100.0, offM = 60.0)), emptySet(), emptySet()))
    }

    @Test fun nearestAheadWins() =
        assertEquals("b", StillThere.candidate(route, 1_000.0, listOf(r("a", 400.0), r("b", 100.0)), emptySet(), emptySet())!!.first.id)

    @Test fun stillThereSkipsOfficialOwnAsked() {
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", 100.0, src = ReportSource.OFFICIAL)), emptySet(), emptySet()))
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", 100.0)), emptySet(), setOf("a")))
        assertNull(StillThere.candidate(route, 1_000.0, listOf(r("a", 100.0)), setOf("a"), emptySet()))
    }
}

class PromptArbiterTest {
    private var now = 0L
    private val a = PromptArbiter({ now })
    private val report = Report("r", ReportType.CRASH, 0.0, 0.0, ReportSource.USER, 0, 0)
    private fun stillThere(reportAlongM: Double = 400.0) = Prompt.StillThere(report, reportAlongM)
    private val faster = Prompt.FasterRoute(RouteChoice("x"), 5, FasterReason.TRAFFIC)
    private val leftArea = Prompt.LeftArea("Georgia Community")

    @Test fun arbiterPriority() { a.offer(faster); a.offer(stillThere()); a.tick(1_000.0, 0.0); assertEquals(PromptKind.STILL_THERE, a.current.value!!.kind) }

    @Test fun leftAreaPreempts() {
        a.offer(stillThere()); a.tick(1_000.0, 0.0); a.offer(leftArea); a.tick(1_000.0, 0.0)
        assertEquals(PromptKind.LEFT_AREA, a.current.value!!.kind)
    }

    @Test fun shownNotPreemptedByLower() {
        a.offer(faster); a.tick(1_000.0, 0.0); a.offer(stillThere()); a.tick(1_000.0, 0.0)
        assertEquals(PromptKind.FASTER_ROUTE, a.current.value!!.kind)
        a.answer(); a.tick(1_000.0, 0.0); assertEquals(PromptKind.STILL_THERE, a.current.value!!.kind)
    }

    @Test fun quietNearManeuver() { a.offer(faster); a.tick(250.0, 0.0); assertNull(a.current.value); a.tick(800.0, 50.0); assertNotNull(a.current.value) }

    @Test fun staleStillThereDropped() {
        a.offer(stillThere(reportAlongM = 400.0)); a.tick(100.0, 0.0); a.tick(100.0, 450.0); a.tick(1_000.0, 450.0)
        assertNull(a.current.value)
    }

    @Test fun timesOutAfter10s() { a.offer(faster); a.tick(1_000.0, 0.0); now += 10_001; a.tick(1_000.0, 0.0); assertNull(a.current.value) }

    @Test fun duplicatesIgnored() {
        a.offer(faster); a.offer(faster.copy(savesMin = 9)); a.tick(1_000.0, 0.0); a.answer(); a.tick(1_000.0, 0.0)
        assertNull(a.current.value)
    }
}

class FasterRouteTest {
    @Test fun fasterNeeds3Min() {
        assertNull(FasterRoute.evaluate(1_000.0, 830.0, 0, 0, 0))
        assertEquals(3 to FasterReason.TRAFFIC, FasterRoute.evaluate(1_000.0, 820.0, 0, 0, 0))
        assertEquals(6 to FasterReason.CRASH, FasterRoute.evaluate(1_000.0, 640.0, 0, 0, 1))
    }

    @Test fun fasterAvoidsClosureAnySaving() = assertEquals(0 to FasterReason.CLOSURE, FasterRoute.evaluate(1_000.0, 1_010.0, 1, 0, 0))

    @Test fun closureOnBothNotOffered() = assertNull(FasterRoute.evaluate(1_000.0, 990.0, 1, 1, 0))
}

class RecheckPolicyTest {
    private var now = 0L
    private val p = RecheckPolicy({ now })

    @Test fun recheckRules() {
        assertFalse(p.shouldRecheck(false, false, 0.0, true, true))
        assertTrue(p.shouldRecheck(true, false, 0.0, true, true)); p.markChecked()
        assertFalse(p.shouldRecheck(true, false, 0.0, true, true))
        now += 180_001
        assertTrue(p.shouldRecheck(false, false, 600.0, true, true))
        assertFalse(p.shouldRecheck(true, true, 900.0, false, true))
        assertFalse(p.shouldRecheck(true, true, 900.0, true, false))
    }

    @Test fun slowSeenAtLastCheckDoesNotRetrigger() {
        assertTrue(p.shouldRecheck(false, false, 700.0, true, true)); p.markChecked()
        now += 200_000
        assertFalse(p.shouldRecheck(false, false, 900.0, true, true))
        assertTrue(p.shouldRecheck(false, false, 1_300.0, true, true))
    }
}
