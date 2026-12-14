package org.privatenav.app.testing

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.privatenav.app.AppGraph
import org.privatenav.app.data.ServerChecker
import org.privatenav.core.server.CheckResult
import org.privatenav.core.server.Server
import org.privatenav.core.server.ServerInfo
import org.privatenav.core.server.ServerJson
import java.util.UUID

/** Records every address it is asked to check; answers from [answers] (default: Unreachable). */
class FakeChecker(var answers: (String) -> CheckResult = { CheckResult.Unreachable }) : ServerChecker {
    val checked = mutableListOf<String>()
    override suspend fun check(address: String): CheckResult {
        checked += address
        return answers(address)
    }
}

/** A square coverage around Atlanta. */
const val ATLANTA_SQUARE = """{"type":"Polygon","coordinates":[[[-85.0,33.0],[-84.0,33.0],[-84.0,34.5],[-85.0,34.5],[-85.0,33.0]]]}"""

fun serverInfo(name: String, base: String, logsOff: Boolean = true, coverage: String = ATLANTA_SQUARE, segments: Boolean = false): ServerInfo =
    ServerJson.decodeFromString(
        ServerInfo.serializer(),
        """{"name":"$name","version":"1","coverage":$coverage,
           "services":{"routing":"$base/route-svc","tiles":"$base/tiles","search":"$base/search"${if (segments) ""","segments":"$base/segments"""" else ""}},
           ${if (segments) """"map_data":{"version":"2026-12-01","state":"Georgia"},""" else ""}
           "privacy":{"access_logs":${!logsOff},"accounts":false}}""",
    )

fun testServer(name: String = "Georgia Community", base: String = "https://georgia.privatenav.example", logsOff: Boolean = true, coverage: String = ATLANTA_SQUARE, segments: Boolean = false): Server =
    Server.from(base.trimEnd('/'), serverInfo(name, base.trimEnd('/'), logsOff, coverage, segments))!!

fun testGraph(checker: FakeChecker = FakeChecker(), nowMs: () -> Long = System::currentTimeMillis): AppGraph =
    AppGraph(ApplicationProvider.getApplicationContext<Application>(), "t-" + UUID.randomUUID(), checker, nowMs)

/** Waits for work that hops between the main looper and background threads (DataStore, Dispatchers.IO). */
fun awaitTrue(timeoutMs: Long = 5_000, condition: () -> Boolean) {
    val end = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < end) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        if (condition()) return
        Thread.sleep(20)
    }
    throw AssertionError("condition not met in $timeoutMs ms")
}
