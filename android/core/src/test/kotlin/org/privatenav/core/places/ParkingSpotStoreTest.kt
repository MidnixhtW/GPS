package org.privatenav.core.places

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.geo.LatLng

class ParkingSpotStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = 1_000_000L

    private fun store() = ParkingSpotStore(java.io.File(tmp.root, "parking.json"), { now })

    @Test fun savesAndLoads() {
        store().save(LatLng(33.75, -84.39))
        assertEquals(ParkingSpot(LatLng(33.75, -84.39), 1_000_000L), store().load())
    }

    @Test fun nextSaveReplaces() {
        val s = store()
        s.save(LatLng(1.0, 2.0)); now += 1; s.save(LatLng(3.0, 4.0))
        assertEquals(LatLng(3.0, 4.0), store().load()!!.at)
    }

    @Test fun forgetDeletesTheFile() {
        val s = store()
        s.save(LatLng(1.0, 2.0)); s.forget()
        assertNull(store().load())
        assertFalse(java.io.File(tmp.root, "parking.json").exists())
    }

    @Test fun olderThanSevenDaysIsForgotten() {
        store().save(LatLng(1.0, 2.0))
        now += ParkingSpotStore.MAX_AGE_MS - 1
        assertEquals(LatLng(1.0, 2.0), store().load()!!.at)
        now += 2
        assertNull(store().load())
        assertFalse(java.io.File(tmp.root, "parking.json").exists())
    }

    @Test fun corruptFileReadsAsNoSpot() {
        java.io.File(tmp.root, "parking.json").writeText("{oops")
        assertNull(store().load())
    }

    @Test fun spotFromTheFutureIsForgotten() {
        store().save(LatLng(1.0, 2.0))
        now -= 60_000
        // A clock set back must not keep a spot forever.
        assertEquals(LatLng(1.0, 2.0), store().load()!!.at)
        now -= ParkingSpotStore.MAX_AGE_MS
        assertNull(store().load())
    }
}
