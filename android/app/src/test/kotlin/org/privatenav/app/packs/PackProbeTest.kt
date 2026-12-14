package org.privatenav.app.packs

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.app.routing.EngineCache
import org.privatenav.app.routing.ValhallaEngine
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.testing.FixturePacks
import java.io.File

class PackProbeTest {
    private val pack = FixturePacks().pack().let { b ->
        InstalledPack("georgia", "2027-01-02", File("/nonexistent"), PackFormat.parseManifest(b.manifestBytes))
    }

    private class Engine(val answer: () -> String) : ValhallaEngine {
        val inputs = mutableListOf<String>()
        override fun route(requestJson: String): String = answer().also { inputs += requestJson }
        override fun close() {}
    }

    private val ok = """{"trip":{"locations":[],"legs":[{"summary":{"length":1.2}}],"summary":{"length":1.2,"time":90},
        |"status_message":"Found route between points","status":0,"units":"kilometers"}}""".trimMargin()

    @Test fun routesTheManifestProbeOnce() = runBlocking {
        val engine = Engine { ok }
        assertEquals(PackProbe.Result.OK, PackProbe.run(EngineCache { engine }, pack))
        val body = Json.parseToJsonElement(engine.inputs.single()).jsonObject
        val locs = body["locations"]!!.jsonArray.map { it.jsonObject }
        assertEquals(33.7, locs[0]["lat"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(-84.4, locs[0]["lon"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(33.71, locs[1]["lat"]!!.jsonPrimitive.double, 1e-9)
        assertEquals(-84.38, locs[1]["lon"]!!.jsonPrimitive.double, 1e-9)
        assertEquals("auto", body["costing"]!!.jsonPrimitive.content)
    }

    @Test fun anErrorReplyOrAnEngineFailureFailsTheProbe() = runBlocking {
        val noRoute = """{"error_code":171,"error":"No suitable edges near location","status_code":400,"status":"Bad Request"}"""
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { Engine { noRoute } }, pack))
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { Engine { "not json" } }, pack))
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { Engine { """{"trip":{"status":2,"legs":[]}}""" } }, pack))
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { Engine { throw IllegalStateException("tile version") } }, pack))
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { throw IllegalStateException("createActor returned 0") }, pack))
    }

    @Test fun anEngineThatCantLoadIsNotThePacksFault() = runBlocking {
        assertEquals(PackProbe.Result.NO_ENGINE, PackProbe.run(EngineCache { throw UnsatisfiedLinkError("libvalhalla-wrapper.so") }, pack))
    }

    @Test fun withoutAProbeTheEngineMustStillOpen() = runBlocking {
        val bare = pack.copy(manifest = pack.manifest.copy(probe = null))
        val engine = Engine { ok }
        assertEquals(PackProbe.Result.OK, PackProbe.run(EngineCache { engine }, bare))
        assertTrue("nothing to route", engine.inputs.isEmpty())
        assertEquals(PackProbe.Result.FAILED, PackProbe.run(EngineCache { throw IllegalStateException("bad config") }, bare))
    }

    @Test fun aPassingHiccupIsTriedOnceMore() = runBlocking {
        var opens = 0
        val engine = Engine { ok }
        // Writing the engine's config hit a passing I/O error the first time.
        val cache = EngineCache { _ -> if (opens++ == 0) throw java.io.IOException("disk busy") else engine }
        assertEquals(PackProbe.Result.OK, PackProbe.run(cache, pack))
        assertEquals(2, opens)
    }
}
