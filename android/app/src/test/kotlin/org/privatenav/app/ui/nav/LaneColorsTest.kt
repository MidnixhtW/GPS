package org.privatenav.app.ui.nav

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.app.ui.theme.Contrast
import org.privatenav.app.ui.theme.PnColors
import org.privatenav.app.ui.theme.PnPalette

/** Owner audit R2: every lane mark holds 3:1 non-text contrast (WCAG 1.4.11) on the guide sign, day and night. */
class LaneColorsTest {
    private val palettes = listOf("day" to PnColors.Day, "night" to PnColors.Night)

    private fun check(what: String, name: String, fg: Color, bg: Color) {
        val r = Contrast.ratio(fg, bg)
        assertTrue("$name $what: ${"%.2f".format(r)}:1 < 3:1", r >= 3.0)
    }

    @Test fun contrastMathMatchesWcag() {
        assertEquals(21.0, Contrast.ratio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, Contrast.ratio(Color.White, Color.White), 0.01)
        // Design section 8: night white on guide is 7.2:1.
        assertEquals(7.2, Contrast.ratio(PnColors.Night.onGuide, PnColors.Night.guide), 0.1)
    }

    @Test fun activeLaneIsFilledAndItsArrowStandsOut() {
        palettes.forEach { (name, p: PnPalette) ->
            val c = LaneColors.of(p)
            check("active fill vs sign", name, c.activeFill, p.guide)
            check("active arrow vs fill", name, c.activeArrow, Contrast.over(c.activeFill, p.guide))
        }
    }

    @Test fun inactiveLaneStrokeAndArrowHold3To1() {
        palettes.forEach { (name, p) ->
            val c = LaneColors.of(p)
            check("inactive stroke", name, c.inactive, p.guide)
            assertEquals(0.7f, c.inactive.alpha, 0.05f)
        }
    }
}
