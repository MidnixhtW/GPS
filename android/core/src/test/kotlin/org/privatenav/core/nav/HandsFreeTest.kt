package org.privatenav.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeTriggerTest {
    private var now = 0L
    private val t = HandsFreeTrigger({ now })

    /** Presses volume-down at the given gaps; returns the times at which a possible double asked to be confirmed. */
    private fun downs(vararg gapsMs: Long): List<Long> = gapsMs.toList().mapNotNull { gap ->
        now += gap
        t.onVolumePress(down = true)?.let { now + it }
    }

    /** Runs every confirmation at its due time (later presses already happened) and counts the confirmed ones. */
    private fun confirmed(due: List<Long>): Int = due.count { at -> now = maxOf(now, at); t.confirm() }

    @Test fun anIsolatedDoublePressIsConfirmedAfterAQuietGap() {
        val due = downs(5_000, 400)
        assertEquals(listOf(now + 600), due)
        now += 599
        assertFalse(t.confirm())
        now += 1
        assertTrue(t.confirm())
        assertFalse(t.confirm()) // once
    }

    @Test fun slowPressesAreNoDouble() = assertTrue(downs(5_000, 700).isEmpty())

    @Test fun aThirdPressRightAfterSpoilsTheDouble() {
        val due = downs(5_000, 300, 300)
        assertEquals(0, confirmed(due))
    }

    @Test fun sixQuickTapsToTurnMusicDownNeverConfirm() {
        val due = downs(5_000, 200, 200, 200, 200, 200)
        now += 2_000
        assertEquals(0, confirmed(due))
    }

    @Test fun aVolumePressInTheSecondBeforeSpoilsTheDouble() {
        now = 5_000
        t.onVolumePress(down = false) // volume up
        assertTrue(downs(500, 300).isEmpty())
        now += 2_000
        assertEquals(1, confirmed(downs(0, 300))) // after a quiet second it works again
    }

    @Test fun aCancelPressCannotStartADouble() {
        now = 5_000
        t.onCancelPress()
        assertTrue(downs(300).isEmpty())
    }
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
