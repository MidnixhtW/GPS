package org.privatenav.app.data

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.core.settings.ThemeMode
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun settingsRoundTrip() = runTest {
        val store = SettingsStore(context, "t-" + UUID.randomUUID())
        store.update { it.copy(theme = ThemeMode.NIGHT) }
        assertEquals(ThemeMode.NIGHT, store.settings.first().theme)
    }

    @Test fun emptyStoreGivesDefaults() = runTest {
        val store = SettingsStore(context, "t-" + UUID.randomUUID())
        assertEquals(store.defaultSettings, store.current())
    }

    @Test fun backupDisabled() {
        val ai = context.packageManager.getApplicationInfo(context.packageName, 0)
        assertEquals(0, ai.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
}
