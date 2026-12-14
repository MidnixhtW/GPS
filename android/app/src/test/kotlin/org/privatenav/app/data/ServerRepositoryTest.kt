package org.privatenav.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class ServerRepositoryTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = SettingsStore(context, "t-" + UUID.randomUUID())
    private val allowlist = HostAllowlist()

    private fun info(name: String, host: String): ServerInfo = ServerJson.decodeFromString(
        ServerInfo.serializer(),
        """{"name":"$name","version":"1","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]},
           "services":{"routing":"https://$host/route-svc","tiles":"https://tiles.$host/t","search":"https://$host/search"},
           "privacy":{"access_logs":false,"accounts":false}}""",
    )

    private fun server(name: String, host: String) = Server.from("https://$host", info(name, host))!!

    @Test fun allowlistFollowsServers() = runTest {
        val repo = ServerRepository(store, { CheckResult.Unreachable }, allowlist)
        val a = server("A", "a.example")
        repo.add(a, makePrimary = true)
        assertTrue(allowlist.allows("a.example"))
        // Only the server's own host: a service URL elsewhere is never allowlisted (privacy review I6).
        assertFalse(allowlist.allows("tiles.a.example"))
        assertEquals(setOf("a.example"), allowlist.current())
        repo.remove(a.address)
        assertFalse(allowlist.allows("a.example"))
        assertTrue(allowlist.current().isEmpty())
    }

    @Test fun primaryIsFirst() = runTest {
        val repo = ServerRepository(store, { CheckResult.Unreachable }, allowlist)
        repo.add(server("A", "a.example"), makePrimary = true)
        repo.add(server("B", "b.example"), makePrimary = false)
        assertEquals("A", repo.registry.value.primary?.info?.name)
        repo.add(server("C", "c.example"), makePrimary = true)
        assertEquals(listOf("C", "A", "B"), repo.servers.value.map { it.info.name })
    }

    @Test fun unreachableKeepsCachedInfo() = runTest {
        ServerRepository(store, { CheckResult.Unreachable }, allowlist).add(server("Cached A", "a.example"), true)
        val fresh = ServerRepository(store, { CheckResult.Unreachable }, HostAllowlist())
        fresh.refresh()
        assertEquals(listOf("Cached A"), fresh.servers.value.map { it.info.name })
    }

    @Test fun refreshUpdatesInfo() = runTest {
        ServerRepository(store, { CheckResult.Unreachable }, allowlist).add(server("Old", "a.example"), true)
        val repo = ServerRepository(store, { CheckResult.Found(server("New", "a.example")) }, allowlist)
        repo.refresh()
        assertEquals("New", repo.servers.value.single().info.name)
        val reloaded = ServerRepository(store, { CheckResult.Unreachable }, HostAllowlist())
        reloaded.load()
        assertEquals("New", reloaded.servers.value.single().info.name)
    }
}
