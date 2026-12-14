package org.privatenav.core.pack

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.geo.LatLng
import org.privatenav.core.testing.FixturePacks
import java.io.File

class PackRegistryTest {
    private val fx = FixturePacks()

    private fun installed(b: FixturePacks.Built) = InstalledPack(b.manifest.id, b.manifest.version, File("/nonexistent/${b.dir}"), b.manifest)

    // Georgia-ish box, a Florida-ish box to its south (touching at 30.1), and Georgia's routing area 0.3° wider.
    private val georgia = installed(fx.pack(routingBbox = listOf(-86.3, 29.8, -80.3, 35.5)))
    private val florida = installed(fx.pack(id = "florida", name = "Florida", bbox = listOf(-87.6, 24.5, -80.0, 30.1)))
    private val atlanta = LatLng(33.75, -84.39)
    private val miami = LatLng(25.76, -80.19)

    @Test fun packAtUsesCoverage() {
        val r = PackRegistry(listOf(georgia, florida))
        assertEquals("georgia", r.packAt(atlanta)?.id)
        assertEquals("florida", r.packAt(miami)?.id)
        assertNull(r.packAt(LatLng(40.7, -74.0)))
        assertTrue(r.covers(atlanta)); assertFalse(r.covers(LatLng(40.7, -74.0)))
        // Inside Georgia's routing buffer but outside its coverage: not covered.
        assertFalse(r.covers(LatLng(35.4, -84.0)))
        assertFalse(r.isEmpty)
    }

    @Test fun tripNeedsOnePackForAllPoints() {
        val r = PackRegistry(listOf(georgia, florida))
        assertNull(r.packForTrip(listOf(atlanta, miami)))
        assertEquals("georgia", r.packForTrip(listOf(atlanta, LatLng(32.08, -81.09)))?.id)
        assertNull(r.packForTrip(emptyList()))
    }

    @Test fun bufferAreaCountsForTrip() {
        val r = PackRegistry(listOf(georgia))
        val justOverTheLine = LatLng(35.4, -84.0)
        assertNull(r.packAt(justOverTheLine))
        assertEquals("georgia", r.packForTrip(listOf(atlanta, justOverTheLine))?.id)
    }

    @Test fun newestWinsOnOverlap() {
        val older = installed(fx.pack(id = "southeast", name = "Southeast", version = "2027-01-01", bbox = listOf(-90.0, 24.0, -75.0, 37.0)))
        val newer = installed(fx.pack(version = "2027-03-01"))
        val r = PackRegistry(listOf(older, newer))
        assertEquals("georgia", r.packAt(atlanta)?.id)
        assertEquals("georgia", r.packForTrip(listOf(atlanta))?.id)
        assertEquals("southeast", r.packAt(miami)?.id)
        assertEquals("georgia", PackRegistry(listOf(newer, older)).packAt(atlanta)?.id)
    }

    @Test fun emptyRegistry() {
        assertTrue(PackRegistry.EMPTY.isEmpty)
        assertNull(PackRegistry.EMPTY.packAt(atlanta))
        assertNull(PackRegistry.EMPTY.packForTrip(listOf(atlanta)))
    }
}
