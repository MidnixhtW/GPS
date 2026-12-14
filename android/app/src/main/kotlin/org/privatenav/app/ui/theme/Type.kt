package org.privatenav.app.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.privatenav.app.R

/** Atkinson Hyperlegible Next (SIL OFL 1.1), bundled. */
val Atkinson = FontFamily(
    Font(R.font.atkinson_hyperlegible_next_regular, FontWeight.Normal),
    Font(R.font.atkinson_hyperlegible_next_semibold, FontWeight.SemiBold),
    Font(R.font.atkinson_hyperlegible_next_bold, FontWeight.Bold),
    Font(R.font.atkinson_hyperlegible_next_extrabold, FontWeight.ExtraBold),
)

private fun style(size: Int, weight: FontWeight) = TextStyle(
    fontFamily = Atkinson,
    fontSize = size.sp,
    fontWeight = weight,
    fontFeatureSettings = "tnum",
)

/** Type roles from the design (section 3). Tabular numbers everywhere. */
object PnType {
    val driveXl = style(48, FontWeight.ExtraBold)
    val driveL = style(28, FontWeight.ExtraBold)
    val driveM = style(20, FontWeight.SemiBold)
    val head = style(28, FontWeight.ExtraBold)
    val title = style(22, FontWeight.Bold)
    val body = style(16, FontWeight.Normal)
    val label = style(14, FontWeight.SemiBold)
}
