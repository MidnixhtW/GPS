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
