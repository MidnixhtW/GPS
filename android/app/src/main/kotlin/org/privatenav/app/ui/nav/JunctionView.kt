package org.privatenav.app.ui.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.LocalPnPalette
import org.privatenav.core.nav.Branch
import org.privatenav.core.nav.JunctionModel

/** Road grey on the guide-green card. */
private val RoadGrey = Color(0xFF6B7772)

/** TalkBack label: "Junction: Use the right 2 lanes" (the same sentence as the turn sign's lane row). */
fun junctionLabel(j: JunctionModel): String =
    "Junction: " + (laneAdvice(j.lanes.map { it.use }) ?: "Any lane")

/**
 * A 140 dp guide-sign card under the turn sign: the road in grey, the branch to take in white, and the lanes with
 * white arrows, the ones to use filled. Drawn on the phone from the route's lane data.
 */
@Composable
fun JunctionView(j: JunctionModel, modifier: Modifier = Modifier) {
    val p = LocalPnPalette.current
    val label = junctionLabel(j)
    Surface(
        color = p.guide,
        contentColor = p.onGuide,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = 6.dp,
        modifier = modifier.fillMaxWidth().height(140.dp).clearAndSetSemantics {
            contentDescription = label
            testTag = "junction"
        },
    ) {
        Box(Modifier.fillMaxSize().padding(12.dp)) {
            val white = p.onGuide
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val road = w * 0.22f
                val cx = w / 2
                val fork = h * 0.42f
                // The road ahead and the roads leaving the junction, in grey.
                drawLine(RoadGrey, Offset(cx, h), Offset(cx, 0f), strokeWidth = road)
                drawLine(RoadGrey, Offset(cx, fork), Offset(cx - w * 0.45f, 0f), strokeWidth = road * 0.6f, cap = StrokeCap.Round)
                drawLine(RoadGrey, Offset(cx, fork), Offset(cx + w * 0.45f, 0f), strokeWidth = road * 0.6f, cap = StrokeCap.Round)
                // The way to go, in white, from the lanes to the branch.
                val path = Path().apply {
                    moveTo(cx, h * 0.62f)
                    lineTo(cx, fork)
                    when (j.branch) {
                        Branch.LEFT -> lineTo(cx - w * 0.40f, h * 0.06f)
                        Branch.RIGHT -> lineTo(cx + w * 0.40f, h * 0.06f)
                        Branch.STRAIGHT -> lineTo(cx, h * 0.04f)
                    }
                }
                drawPath(path, white, style = Stroke(width = road * 0.28f, cap = StrokeCap.Round))
            }
            Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                j.lanes.forEach { lane ->
                    val way = j.branch.name.lowercase()
                    val dir = if (lane.use) lane.directions.firstOrNull { way in it } ?: lane.directions.firstOrNull() else lane.directions.firstOrNull()
                    val shape = RoundedCornerShape(8.dp)
                    Box(
                        Modifier.size(36.dp)
                            .then(if (lane.use) Modifier.background(white, shape) else Modifier.background(p.guide, shape))
                            .border(1.5.dp, if (lane.use) white else white.copy(alpha = LaneColors.INACTIVE_ALPHA), shape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_arrow),
                            contentDescription = null,
                            tint = if (lane.use) p.guide else white.copy(alpha = LaneColors.INACTIVE_ALPHA),
                            modifier = Modifier.size(24.dp).rotate(laneDegrees(dir)),
                        )
                    }
                }
            }
        }
    }
}
