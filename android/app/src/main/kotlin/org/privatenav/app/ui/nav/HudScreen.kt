package org.privatenav.app.ui.nav

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import org.privatenav.app.R
import org.privatenav.app.ui.theme.PnType
import org.privatenav.core.format.Distances
import org.privatenav.core.nav.displaySpeed
import org.privatenav.core.poi.PoiKind

/** Exposes the mirror's horizontal scale (-1) to tests and accessibility tools. */
val HudMirrorKey = SemanticsPropertyKey<Float>("HudMirrorScaleX")

private const val MIRROR_X = -1f

/**
 * Heads-up display: black, mirrored left to right so it reads correctly reflected in the windshield, with the
 * arrow, distance (twice the turn sign's size), speed and any camera alert. Screen brightness is at maximum while
 * it is shown and goes back to the phone's own setting after. Tap anywhere to leave.
 */
@Composable
fun HudScreen(s: NavUi, onExit: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.hud_label)
    MaxBrightness()
    Box(
        modifier.fillMaxSize().background(Color.Black)
            .clickable(onClickLabel = stringResource(R.string.hud_leave), onClick = onExit)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.graphicsLayer { scaleX = MIRROR_X }.semantics { testTag = "hud-mirror"; set(HudMirrorKey, MIRROR_X) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val d = s.drive
            Icon(
                painterResource(R.drawable.ic_arrow),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(160.dp).rotate(arrowDegrees(d.cue?.modifier)),
            )
            d.distanceToManeuverM?.let {
                Text(Distances.short(it, s.units), style = PnType.driveXl.copy(fontSize = PnType.driveXl.fontSize * 2), color = Color.White, maxLines = 1)
            }
            d.speedKmh?.let {
                Text(displaySpeed(it, s.units).toString(), style = PnType.driveXl, color = Color.White)
            }
            s.camera?.let { c ->
                val kind = stringResource(if (c.poi.kind == PoiKind.RED_LIGHT_CAMERA) R.string.camera_red_light else R.string.camera_speed)
                Text(stringResource(R.string.camera_in, kind, Distances.short(c.aheadM, s.units)), style = PnType.driveL, color = Color.White)
            }
        }
    }
}

/** Full brightness while composed; the phone's own brightness again when it leaves. */
@Composable
private fun MaxBrightness() {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        val window = activity.window
        val before = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        onDispose {
            window.attributes = window.attributes.apply {
                screenBrightness = if (before == WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else before
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
