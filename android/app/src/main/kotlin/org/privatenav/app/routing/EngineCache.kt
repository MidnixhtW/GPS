package org.privatenav.app.routing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.privatenav.core.pack.InstalledPack

/**
 * One Valhalla engine per installed pack version (spec §15.3), created when first used. Every call, reopen and close
 * runs under one mutex, so the native engines never see two calls at once (one route at a time also bounds memory).
 * Calls run on [Dispatchers.Default].
 *
 * A newer version of a pack replaces the older version's engine. [close] (pack deleted or replaced) closes the engine
 * at once when no call is running, else as soon as the running call returns.
 *
 * If the native library can't load ([LinkageError]: UnsatisfiedLinkError, NoClassDefFoundError,
 * ExceptionInInitializerError), on-device routing is off for the rest of the process ([available] false): every call
 * throws [EngineUnavailableException] at once, and the route chooser falls back to a server or says so. Never a crash.
 */
class EngineCache(private val factory: (InstalledPack) -> ValhallaEngine) {
    @Volatile private var unavailable: Throwable? = null

    /** False once the native engine failed to load in this process. */
    val available: Boolean get() = unavailable == null

    private val mutex = Mutex()
    private val lock = Any()
    private val engines = HashMap<String, Pair<String, ValhallaEngine>>() // id -> (version, engine)
    private val retired = ArrayList<ValhallaEngine>() // dropped while a call ran; closed when it ends

    suspend fun <T> use(pack: InstalledPack, block: (ValhallaEngine) -> T): T = withContext(Dispatchers.Default) {
        unavailable?.let { throw EngineUnavailableException(it) }
        try {
            call(pack, block)
        } finally {
            drain()
        }
    }

    private suspend fun <T> call(pack: InstalledPack, block: (ValhallaEngine) -> T): T =
        mutex.withLock {
            unavailable?.let { throw EngineUnavailableException(it) }
            try {
                block(engineFor(pack))
            } catch (e: LinkageError) {
                unavailable = e
                synchronized(lock) { engines.values.forEach { retired += it.second }; engines.clear() }
                throw EngineUnavailableException(e)
            } finally {
                closeRetired()
            }
        }

    /**
     * Closes engines retired after the running call's own cleanup but before it let go of the mutex (a [close] whose
     * tryLock failed in that gap), so a dropped engine and its cache never outlive the call.
     */
    private fun drain() {
        while (synchronized(lock) { retired.isNotEmpty() } && mutex.tryLock()) {
            try {
                closeRetired()
            } finally {
                mutex.unlock()
            }
        }
    }

    /** Closes the pack's engine; the next [use] opens a fresh one (traffic mode "reopen", spec §7.4). */
    suspend fun reopen(pack: InstalledPack) = withContext(Dispatchers.Default) {
        mutex.withLock {
            synchronized(lock) { engines.remove(pack.id)?.let { retired += it.second } }
            closeRetired()
        }
    }

    /** The pack was deleted or replaced: its engine is dropped and closed (at once when idle, else after the call). */
    fun close(id: String) {
        synchronized(lock) { engines.remove(id)?.let { retired += it.second } ?: return }
        if (mutex.tryLock()) {
            try {
                closeRetired()
            } finally {
                mutex.unlock()
            }
        }
    }

    /** Closes the engines of packs no longer installed, or installed at another version (see [close]). */
    fun retain(installed: List<InstalledPack>) {
        val current = installed.associate { it.id to it.version }
        val stale = synchronized(lock) { engines.filter { (id, e) -> current[id] != e.first }.keys.toList() }
        stale.forEach(::close)
    }

    /** Called with the mutex held. */
    private fun engineFor(pack: InstalledPack): ValhallaEngine {
        synchronized(lock) {
            engines[pack.id]?.let { (version, engine) ->
                if (version == pack.version) return engine
                engines.remove(pack.id)
                retired += engine
            }
        }
        closeRetired()
        val engine = factory(pack)
        synchronized(lock) { engines[pack.id] = pack.version to engine }
        return engine
    }

    /** Called with the mutex held, so none of these is in use. */
    private fun closeRetired() {
        val done = synchronized(lock) { retired.toList().also { retired.clear() } }
        for (e in done) {
            try {
                e.close()
            } catch (_: Exception) {
            } catch (_: LinkageError) {
            }
        }
    }
}
