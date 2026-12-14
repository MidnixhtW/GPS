package org.privatenav.core.places

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.privatenav.core.geo.LatLng

class PlacesStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file by lazy { tmp.root.resolve("places.json") }
    private val s by lazy { PlacesStore(file) }
    private fun home(id: String) = Place(id, "Home", null, LatLng(1.0, 1.0), PlaceKind.HOME)
    private fun place(i: Int) = Place("p$i", "Place $i", null, LatLng(33.0 + i * 0.01, -84.0), PlaceKind.FAVORITE)
    private val fav = Place("f", "Piedmont Park", "Atlanta, Georgia", LatLng(33.78, -84.37), PlaceKind.FAVORITE)

    @Test fun homeReplacesHome() = runTest {
        s.save(home("a")); s.save(home("b"))
        assertEquals(listOf("b"), s.places.value.filter { it.kind == PlaceKind.HOME }.map { it.id })
    }

    @Test fun recentsOffByDefaultNoop() = runTest { s.addRecent(place(1), enabled = false); assertTrue(s.places.value.isEmpty()) }

    @Test fun recentsCappedAndDeduped() = runTest {
        repeat(25) { s.addRecent(place(it), true) }
        assertEquals(20, s.places.value.count { it.kind == PlaceKind.RECENT })
        s.addRecent(place(24).copy(id = "dup"), true)
        assertEquals(20, s.places.value.count { it.kind == PlaceKind.RECENT })
        assertEquals("dup", s.places.value.first { it.kind == PlaceKind.RECENT }.id)
    }

    @Test fun persistsAcrossInstances() = runTest { s.save(fav); assertEquals(listOf(fav), PlacesStore(file).also { it.load() }.places.value) }

    @Test fun corruptFileIsEmpty() = runTest {
        file.writeText("{nope")
        val c = PlacesStore(file)
        assertTrue(c.places.value.isEmpty())
        c.save(fav); assertEquals(listOf(fav), PlacesStore(file).places.value)
    }

    @Test fun clearRecentsKeepsSaved() = runTest {
        s.save(fav); s.addRecent(place(1), true); s.clearRecents()
        assertEquals(listOf(fav), s.places.value)
    }
}
