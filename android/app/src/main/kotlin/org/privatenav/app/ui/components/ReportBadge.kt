package org.privatenav.app.ui.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.core.hub.ReportType

@DrawableRes
fun badgeRes(type: ReportType): Int = when (type) {
    ReportType.CRASH -> R.drawable.ic_badge_crash
    ReportType.POLICE -> R.drawable.ic_badge_police
    ReportType.HAZARD -> R.drawable.ic_badge_hazard
    ReportType.CLOSED -> R.drawable.ic_badge_closed
    ReportType.CONSTRUCTION -> R.drawable.ic_badge_construction
    ReportType.STALLED -> R.drawable.ic_badge_stalled
}

/**
 * The map's badge for [type]: the same sign shape centered in a 48 dp transparent box (the MapLibre hit
 * test uses the icon's box, so the tap target is 48 dp), in day or night tints.
 */
@DrawableRes
fun mapBadgeRes(type: ReportType, dark: Boolean): Int = when (type) {
    ReportType.CRASH -> if (dark) R.drawable.ic_map_badge_crash_night else R.drawable.ic_map_badge_crash
    ReportType.POLICE -> if (dark) R.drawable.ic_map_badge_police_night else R.drawable.ic_map_badge_police
    ReportType.HAZARD -> if (dark) R.drawable.ic_map_badge_hazard_night else R.drawable.ic_map_badge_hazard
    ReportType.CLOSED -> if (dark) R.drawable.ic_map_badge_closed_night else R.drawable.ic_map_badge_closed
    ReportType.CONSTRUCTION -> if (dark) R.drawable.ic_map_badge_construction_night else R.drawable.ic_map_badge_construction
    ReportType.STALLED -> if (dark) R.drawable.ic_map_badge_stalled_night else R.drawable.ic_map_badge_stalled
}

@StringRes
fun typeLabel(type: ReportType): Int = when (type) {
    ReportType.CRASH -> R.string.type_crash
    ReportType.POLICE -> R.string.type_police
    ReportType.HAZARD -> R.string.type_hazard
    ReportType.CLOSED -> R.string.type_closed
    ReportType.CONSTRUCTION -> R.string.type_construction
    ReportType.STALLED -> R.string.type_stalled
}

/** Shape-coded badge (circle, diamond, octagon) so type never depends on color alone. Decorative: callers label it. */
@Composable
fun ReportBadge(type: ReportType, modifier: Modifier = Modifier, size: Dp = 30.dp) {
    Image(painterResource(badgeRes(type)), contentDescription = null, modifier = modifier.size(size))
}
