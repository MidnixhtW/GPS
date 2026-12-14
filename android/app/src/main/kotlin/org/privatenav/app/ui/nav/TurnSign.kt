package org.privatenav.app.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.privatenav.app.R
import org.privatenav.app.routing.DriveState
import org.privatenav.app.routing.Lane
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.app.ui.theme.PnPalette
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.format.Distances
import org.privatenav.core.settings.Units
import org.privatenav.core.voice.CueManeuver
import org.privatenav.core.voice.CueModifier

/** Spoken label for the sign, read as one unit: "Next turn: in 500 feet, turn right onto Ponce de Leon Ave". */
fun turnSignLabel(drive: DriveState, units: Units): String {
    val action = maneuverText(drive.cue).replaceFirstChar { it.lowercase() }
    val street = drive.street?.let { " onto $it" } ?: ""
    val dist = drive.distanceToManeuverM?.let { "in ${Distances.long(it, units)}, " } ?: ""
    return "Next turn: $dist$action$street"
}

@Composable
fun TurnSign(drive: DriveState, units: Units, modifier: Modifier = Modifier, lanes: Boolean = true) {
    val p = LocalPnPalette.current
    val label = turnSignLabel(drive, units)
    Surface(
        color = p.guide,
        contentColor = p.onGuide,
        shape = RoundedCornerShape(28.dp),
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                Modifier.clearAndSetSemantics { contentDescription = label },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val icon = when {
                    drive.cue?.maneuver == CueManeuver.ARRIVE -> R.drawable.ic_flag
                    drive.cue?.maneuver == CueManeuver.ROUNDABOUT -> R.drawable.ic_roundabout
                    drive.cue?.modifier == CueModifier.UTURN -> R.drawable.ic_uturn
                    else -> R.drawable.ic_arrow
                }
                val rotation = if (icon == R.drawable.ic_arrow) arrowDegrees(drive.cue?.modifier) else 0f
                Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(72.dp).rotate(rotation))
                Column(Modifier.padding(start = 12.dp)) {
                    Text(
                        drive.distanceToManeuverM?.let { Distances.short(it, units) } ?: "",
                        style = PnType.driveXl,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.semantics { testTag = "turn-distance" },
                    )
                    Text(maneuverText(drive.cue), style = PnType.driveM.copy(fontSize = 24.sp, fontWeight = PnType.title.fontWeight))
                    drive.street?.let {
                        Text(
                            "onto $it",
                            style = PnType.driveM,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { testTag = "turn-street" },
                        )
                    }
                }
            }
            if (lanes && drive.lanes.isNotEmpty()) LaneRow(drive.lanes, Modifier.padding(top = 8.dp))
        }
    }
}

/** Lane row colors on the guide sign (design section 4: the active lane is filled). */
data class LaneColors(val activeFill: Color, val activeArrow: Color, val inactive: Color) {
    companion object {
        fun of(p: PnPalette) = LaneColors(
            activeFill = p.onGuide,
            activeArrow = p.guide,
            inactive = p.onGuide.copy(alpha = INACTIVE_ALPHA),
        )

        /** About 4:1 on the sign in both themes; 0.45-0.5 was 2.6:1 (audit R2). */
        const val INACTIVE_ALPHA = 0.7f
    }
}

@Composable
fun LaneRow(lanes: List<Lane>, modifier: Modifier = Modifier) {
    val c = LaneColors.of(LocalPnPalette.current)
    val advice = laneAdvice(lanes.map { it.active })
    Row(
        modifier.semantics { advice?.let { contentDescription = it }; testTag = "lanes" },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        lanes.forEach { lane ->
            val dir = lane.activeDirection ?: lane.directions.firstOrNull()
            val shape = RoundedCornerShape(8.dp)
            Box(
                Modifier.size(40.dp)
                    .then(if (lane.active) Modifier.background(c.activeFill, shape) else Modifier)
                    .border(1.5.dp, if (lane.active) c.activeFill else c.inactive, shape)
                    .semantics {
                        testTag = "lane"
                        if (lane.active) stateDescription = "Use this lane"
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_arrow),
                    contentDescription = null,
                    tint = if (lane.active) c.activeArrow else c.inactive,
                    modifier = Modifier.size(28.dp).rotate(laneDegrees(dir)),
                )
            }
        }
    }
}
