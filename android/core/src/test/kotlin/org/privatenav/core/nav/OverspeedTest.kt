package org.privatenav.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.settings.Units

class OverspeedTest {
    private var mode = OverspeedMode.VISUAL_AND_TONE
    private var units = Units.MILES
    private val m = OverspeedMonitor({ units }, { mode })

    @Test fun needsThreeSeconds() {
        assertFalse(m.update(70.0, 56.3, 0).over); assertFalse(m.update(70.0, 56.3, 2_999).over); assertTrue(m.update(70.0, 56.3, 3_000).over)
    }

    @Test fun toneOncePerEpisode() {
        m.update(70.0, 56.3, 0); assertTrue(m.update(70.0, 56.3, 3_000).playTone); assertFalse(m.update(70.0, 56.3, 4_000).playTone)
    }

    @Test fun episodeEndsAfter10sBelow() {
        m.update(70.0, 56.3, 0); assertTrue(m.update(70.0, 56.3, 3_000).playTone)
        m.update(50.0, 56.3, 5_000); assertFalse(m.update(50.0, 56.3, 15_001).over)
        m.update(70.0, 56.3, 16_000); assertTrue(m.update(70.0, 56.3, 19_000).playTone)
    }

    @Test fun shortDipKeepsEpisode() {
        m.update(70.0, 56.3, 0); m.update(70.0, 56.3, 3_000)
        m.update(50.0, 56.3, 4_000); m.update(70.0, 56.3, 6_000)
        val s = m.update(70.0, 56.3, 9_000)
        assertTrue(s.over); assertFalse(s.playTone)
    }

    @Test fun withinMarginIsFine() = assertFalse(m.update(64.0, 56.3, 10_000).over)

    @Test fun metricMargin() {
        units = Units.KILOMETERS
        m.update(58.5, 50.0, 0); assertTrue(m.update(58.5, 50.0, 3_000).over)
    }

    @Test fun noLimitNoAlert() { m.update(200.0, null, 0); assertFalse(m.update(200.0, null, 10_000).over) }

    @Test fun visualModeNoTone() {
        mode = OverspeedMode.VISUAL; m.update(90.0, 50.0, 0); val s = m.update(90.0, 50.0, 3_000); assertTrue(s.over); assertFalse(s.playTone)
    }

    @Test fun offNeverOver() { mode = OverspeedMode.OFF; m.update(200.0, 50.0, 0); assertFalse(m.update(200.0, 50.0, 5_000).over) }

    @Test fun displaysMph() { assertEquals(35, displaySpeed(56.3, Units.MILES)); assertEquals(56, displaySpeed(56.3, Units.KILOMETERS)) }
}
