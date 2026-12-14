package org.privatenav.app.ui.components

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** Minimum touch target while driving. */
fun Modifier.driveTarget(): Modifier = sizeIn(minWidth = 64.dp, minHeight = 64.dp)

/** Minimum touch target anywhere else. */
fun Modifier.anyTarget(): Modifier = sizeIn(minWidth = 48.dp, minHeight = 48.dp)

/** True when the phone's animator duration scale is 0 ("Remove animations"). */
val LocalReducedMotion: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

fun reducedMotion(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/**
 * Caps the user's font scale for the driving screen, where glanceable layout matters more than size;
 * planning screens scale fully (to 200 %).
 */
@Composable
fun CappedFontScale(max: Float = 1.3f, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    if (d.fontScale <= max) {
        content()
    } else {
        CompositionLocalProvider(LocalDensity provides Density(d.density, max), content = content)
    }
}

/**
 * Map report badges for TalkBack: MapLibre symbols have no accessibility nodes, so the map itself carries
 * one custom action per report shown ("Crash report. Open details."), opening the same details sheet.
 */
@Composable
fun Modifier.reportActions(reports: List<org.privatenav.core.hub.Report>, onOpen: (org.privatenav.core.hub.Report) -> Unit): Modifier {
    if (reports.isEmpty()) return this
    val labels = reports.map { r ->
        androidx.compose.ui.res.stringResource(org.privatenav.app.R.string.report_badge_label, androidx.compose.ui.res.stringResource(typeLabel(r.type)))
    }
    val mapLabel = androidx.compose.ui.res.stringResource(org.privatenav.app.R.string.map_reports_label, reports.size)
    return this.then(
        Modifier.semantics {
            contentDescription = mapLabel
            customActions = reports.mapIndexed { i, r -> CustomAccessibilityAction(labels[i]) { onOpen(r); true } }
        },
    )
}
