package org.privatenav.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Every color token from the design (section 3), for day and night. */
@Immutable
data class PnPalette(
    val surface: Color,
    val surface2: Color,
    val surface3: Color,
    val onSurface: Color,
    val onSurface2: Color,
    val outline: Color,
    val guide: Color,
    val onGuide: Color,
    val report: Color,
    val onReport: Color,
    val route: Color,
    val routeCasing: Color,
    val routeAlt: Color,
    val slow: Color,
    val jam: Color,
    val crash: Color,
    val police: Color,
    val hazard: Color,
    val construction: Color,
    val closed: Color,
    val stalled: Color,
    val danger: Color,
    val dark: Boolean,
)

object PnColors {
    val Day = PnPalette(
        surface = Color(0xFFFFFFFF),
        surface2 = Color(0xFFEEF2EF),
        surface3 = Color(0xFFE2E8E4),
        onSurface = Color(0xFF16201C),
        onSurface2 = Color(0xFF4A5752),
        outline = Color(0xFFC3CCC7),
        guide = Color(0xFF0A6B45),
        onGuide = Color(0xFFFFFFFF),
        report = Color(0xFFFFC629),
        onReport = Color(0xFF1D1A10),
        route = Color(0xFF2F5BEA),
        routeCasing = Color(0xFF1D3FB0),
        routeAlt = Color(0xFF9AA6B2),
        slow = Color(0xFFB87200),
        jam = Color(0xFFD23B2E),
        crash = Color(0xFFC62F28),
        police = Color(0xFF2856D0),
        hazard = Color(0xFFF2B705),
        construction = Color(0xFFE8650F),
        closed = Color(0xFFB3221B),
        stalled = Color(0xFF6E4FC4),
        danger = Color(0xFFB3261E),
        dark = false,
    )

    val Night = PnPalette(
        surface = Color(0xFF1A2420),
        surface2 = Color(0xFF222E29),
        surface3 = Color(0xFF2C3A34),
        onSurface = Color(0xFFE6ECE8),
        onSurface2 = Color(0xFFA9B5AF),
        outline = Color(0xFF43514A),
        guide = Color(0xFF0B5E3D),
        onGuide = Color(0xFFF2F7F4),
        report = Color(0xFFF5BE1F),
        onReport = Color(0xFF1D1A10),
        route = Color(0xFF7F9CFF),
        routeCasing = Color(0xFF3E5BC4),
        routeAlt = Color(0xFF5B6873),
        slow = Color(0xFFF0A92A),
        jam = Color(0xFFFF7866),
        crash = Color(0xFFE0473F),
        police = Color(0xFF4C78F0),
        hazard = Color(0xFFF2B705),
        construction = Color(0xFFEE7425),
        closed = Color(0xFFD23A31),
        stalled = Color(0xFF8C70E0),
        danger = Color(0xFFF2B8B5),
        dark = true,
    )
}
