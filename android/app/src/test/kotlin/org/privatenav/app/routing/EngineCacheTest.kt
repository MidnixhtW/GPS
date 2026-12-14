package org.privatenav.app.routing

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackFormat
import org.privatenav.core.testing.FixturePacks
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class EngineCacheTest {
    private val fx = FixturePacks()

    private fun pack(version: String, id: String = "georgia"): InstalledPack {
        val b = fx.pack(id = id, version = version)
        return InstalledPack(id, version, File("/nonexistent/$id/$version"), PackFormat.parseManifest(b.manifestBytes))
    }

    private class FakeEngine(val name: String, private val inFlight: AtomicInteger, private val maxSeen: AtomicInteger) : ValhallaEngine {
        var closed = false
        val calls = AtomicInteger()
        override fun route(requestJson: String): String {
            val n = inFlight.incrementAndGet()
            maxSeen.accumulateAndGet(n) { a, b -> maxOf(a, b) }
            Thread.sleep(30)
            inFlight.decrementAndGet()
            calls.incrementAndGet()
            return """{"engine":"$name"}"""
        }

        override fun close() {
            closed = true
        }
    }

    private val inFlight = AtomicInteger()
    private val maxSeen = AtomicInteger()
    private val made = mutableListOf<FakeEngine>()
    private val cache = EngineCache { p -> FakeEngine("${p.id}@${p.version}", inFlight, maxSeen).also { synchronized(made) { made += it } } }

    @Test fun oneEnginePerVersion() = runBlocking {
        val v1 = pack("2027-01-02")
        assertEquals("""{"engine":"georgia@2027-01-02"}""", cache.use(v1) { it.route("{}") })
        cache.use(v1) { it.route("{}") }
        assertEquals(1, made.size)
        val v2 = pack("2027-02-02")
        assertEquals("""{"engine":"georgia@2027-02-02"}""", cache.use(v2) { it.route("{}") })
        assertEquals(2, made.size)
        assertTrue("the replaced version's engine is closed", made[0].closed)
        assertFalse(made[1].closed)
        cache.use(pack("2027-01-02", id = "florida")) { it.route("{}") }
        assertEquals(3, made.size)
        assertFalse("another pack's engine stays open", made[1].closed)
    }

    @Test fun callsAreSerialized() = runBlocking {
        val v1 = pack("2027-01-02")
        val other = pack("2027-01-02", id = "florida")
        (1..6).map { i -> async(kotlinx.coroutines.Dispatchers.Default) { cache.use(if (i % 2 == 0) v1 else other) { it.route("{}") } } }.awaitAll()
        assertEquals(1, maxSeen.get())
        assertEquals(6, made.sumOf { it.calls.get() })
    }

    @Test fun reopenClosesAndRecreates() = runBlocking {
        val v1 = pack("2027-01-02")
        cache.use(v1) { it.route("{}") }
        cache.reopen(v1)
        assertTrue(made[0].closed)
        cache.use(v1) { it.route("{}") }
        assertEquals(2, made.size)
        assertFalse(made[1].closed)
    }

    @Test fun closeOnDelete() = runBlocking {
        val v1 = pack("2027-01-02")
        cache.use(v1) { it.route("{}") }
        cache.close("georgia")
        assertTrue(made[0].closed)
        cache.use(v1) { it.route("{}") }
        assertEquals("a new engine after close", 2, made.size)
    }

    @Test fun retainClosesDeletedAndReplacedPacks() = runBlocking {
        cache.use(pack("2027-01-02")) { it.route("{}") }
        cache.use(pack("2027-01-02", id = "florida")) { it.route("{}") }
        cache.retain(listOf(pack("2027-02-02"))) // georgia replaced, florida deleted
        assertTrue(made[0].closed)
        assertTrue(made[1].closed)
        cache.use(pack("2027-02-02")) { it.route("{}") }
        cache.retain(listOf(pack("2027-02-02")))
        assertFalse(made[2].closed)
    }

    @Test fun closeDuringACallClosesWhenTheCallEnds() = runBlocking {
        val v1 = pack("2027-01-02")
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val call = async(kotlinx.coroutines.Dispatchers.Default) {
            cache.use(v1) { e -> started.complete(Unit); runBlocking { release.await() }; e.route("{}") }
        }
        started.await()
        cache.close("georgia")
        assertFalse("not closed under a running call", made[0].closed)
        release.complete(Unit)
        call.await()
        assertTrue(made[0].closed)
    }

    @Test fun nativeLibraryThatFailsToLoadNeverCrashesAndFailsFast() = runBlocking {
        val errors = listOf<() -> Throwable>(
            { UnsatisfiedLinkError("dlopen failed: libvalhalla-wrapper.so") },
            { NoClassDefFoundError("com/valhalla/valhalla/ValhallaKotlin") },
            { ExceptionInInitializerError(RuntimeException("static init")) },
        )
        for (error in errors) {
            val tries = AtomicInteger()
            val broken = EngineCache { _ -> tries.incrementAndGet(); throw error() }
            assertTrue(broken.available)
            repeat(3) {
                try {
                    broken.use(pack("2027-01-02")) { it.route("{}") }
                    org.junit.Assert.fail()
                } catch (e: EngineUnavailableException) {
                    assertTrue(e is java.io.IOException)
                }
            }
            assertFalse("unavailable for the rest of the session", broken.available)
            assertEquals("the native engine isn't tried again", 1, tries.get())
        }
    }

    @Test fun aLinkErrorDuringARouteAlsoMarksTheEngineUnavailable() = runBlocking {
        val cache = EngineCache { _ ->
            object : ValhallaEngine {
                override fun route(requestJson: String): String = throw UnsatisfiedLinkError("route")
                override fun close() {}
            }
        }
        try {
            cache.use(pack("2027-01-02")) { it.route("{}") }
            org.junit.Assert.fail()
        } catch (_: EngineUnavailableException) {
        }
        assertFalse(cache.available)
    }

    @Test fun anOrdinaryEngineFailureLeavesTheEngineAvailable() = runBlocking {
        val cache = EngineCache { _ -> throw IllegalStateException("createActor returned 0") }
        try {
            cache.use(pack("2027-01-02")) { it.route("{}") }
            org.junit.Assert.fail()
        } catch (_: IllegalStateException) {
        }
        assertTrue(cache.available)
    }
}

class OfflineValhallaTest {
    @Test fun neverOpensAConnection() {
        val web = mockwebserver3.MockWebServer().also { it.start() }
        try {
            assertFalse(OfflineValhalla.clientCanFetch(web.url("/tiles/2/000/000/000.gph").toString()))
            assertEquals(0, web.requestCount)
        } finally {
            web.close()
        }
    }

    @Test fun engineIsBuiltFromAConfigFileOnly() {
        // The engine takes a config file and nothing else: there is no way to hand it the app's OkHttp.
        val ctors = MobileValhallaEngine::class.java.constructors
        assertEquals(1, ctors.size)
        assertEquals(listOf(File::class.java), ctors.single().parameterTypes.toList())
    }
}
