package org.privatenav.core.reports

import org.junit.Assert.assertEquals
import org.junit.Test

class AgesTest {
    @Test fun ageText() {
        assertEquals("Reported 12 min ago. Last confirmed 4 min ago.", reportAgeText(88, 96, 100))
        assertEquals("Reported just now.", reportAgeText(101, 101, 100))
        assertEquals("Reported 1 h 5 min ago.", reportAgeText(35, 35, 100))
        assertEquals("Reported 2 h ago. Last confirmed just now.", reportAgeText(0, 120, 120))
    }
}
