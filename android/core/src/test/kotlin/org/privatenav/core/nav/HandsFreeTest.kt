package org.privatenav.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeTriggerTest {
    private var now = 0L
    private val t = HandsFreeTrigger({ now })

    @Test fun volumeDownTwiceQuicklyTriggers() {
        assertFalse(t.onVolumeDown())
        now += 400
        assertTrue(t.onVolumeDown())
    }

    @Test fun volumeDownTwiceSlowlyDoesNot() {
        assertFalse(t.onVolumeDown())
        now += 800
        assertFalse(t.onVolumeDown())
    }

    @Test fun aThirdPressStartsOver() {
        t.onVolumeDown(); now += 300; assertTrue(t.onVolumeDown())
        now += 300
        assertFalse(t.onVolumeDown())
    }

    @Test fun headsetButtonTriggersAtOnce() = assertTrue(t.onHeadsetHook())
}

class JunctionModelTest {
    @Test fun rightExitWithLaneData() {
        val m = junctionModel(listOf(listOf("straight"), listOf("straight"), listOf("right")), listOf(false, false, true), "right")!!
        assertEquals(Branch.RIGHT, m.branch)
        assertEquals(listOf(false, false, true), m.lanes.map { it.use })
    }

    @Test fun slightLeftIsALeftBranch() =
        assertEquals(Branch.LEFT, junctionModel(listOf(listOf("slight left"), listOf("straight")), listOf(true, false), "slight left")!!.branch)

    @Test fun straightWhenNoTurn() =
        assertEquals(Branch.STRAIGHT, junctionModel(listOf(listOf("straight"), listOf("straight")), listOf(true, true), "straight")!!.branch)

    @Test fun oneLaneOrNoLanesIsNoJunction() {
        assertNull(junctionModel(listOf(listOf("straight")), listOf(true), "right"))
        assertNull(junctionModel(emptyList(), emptyList(), "right"))
    }

    @Test fun mismatchedListsAreNoJunction() = assertNull(junctionModel(listOf(listOf("a"), listOf("b")), listOf(true), null))
}
