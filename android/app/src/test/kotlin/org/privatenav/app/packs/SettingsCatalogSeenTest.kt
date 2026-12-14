package org.privatenav.app.packs

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.privatenav.core.settings.Settings
import java.io.IOException
import java.util.Collections

/** Final review I1: the catalog-seen write at the start of every download never crashes on a full disk. */
class SettingsCatalogSeenTest {
    @Test fun aFullDiskWriteIsDroppedAndTheValueIsStillSeen() {
        val uncaught = Collections.synchronizedList(mutableListOf<Throwable>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> uncaught += e })
        val seen = SettingsCatalogSeen(MutableStateFlow(Settings(units = org.privatenav.core.settings.Units.MILES)), { _ -> throw IOException("No space left on device") }, scope)
        seen.put("https://example.org/catalog.json", "2027-01-02T00:00:00Z")
        assertEquals(emptyList<Throwable>(), uncaught.toList())
        assertEquals("2027-01-02T00:00:00Z", seen.get("https://example.org/catalog.json"))
    }
}
