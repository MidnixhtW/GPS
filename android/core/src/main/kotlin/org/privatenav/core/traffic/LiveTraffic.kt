package org.privatenav.core.traffic

import org.privatenav.core.hub.TileSpeed
import org.privatenav.core.speeds.SegmentKey

/**
 * Live hub speeds in one pack's on-device traffic file (spec §7.1 LiveTraffic, §8.3 rule 2): every speed the app
 * reads from a hub for a tile of the pack (the same route-tile-plus-decoy reads as before; nothing extra is asked) is
 * written to its edge, and a speed not seen again for [EXPIRY_MS] goes back to zero, so routes never use speeds nobody
 * updates. Only key rows
 * count: a row with no key, or a key the pack doesn't hold ([edgeFor] null), is skipped. [edgeFor] throws when the
 * pack's data can't be read right now; such keys are skipped this time but not remembered as missing.
 *
 * [tar] gives the open working copy (null: nothing is written, for example with no copy yet or traffic off).
 * Thread-safe.
 */
class LiveTraffic(
    private val tar: () -> TrafficTar?,
    private val edgeFor: (key: String) -> Long?,
    private val nowMs: () -> Long,
) {
    private data class Entry(val edge: Long, val kmh: Int, val fetchedAt: Long)

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    /** Valid keys this pack doesn't hold, so data.sqlite isn't asked again on every tile read (bounded). */
    private val missing = HashSet<String>()

    /** When the file's speeds last changed (0: never), for the "reopen" traffic mode (spec §7.4). */
    @Volatile var changedSinceMs: Long = 0L
        private set

    /** Writes one tile's speeds as a hub published them, and remembers when each was seen. */
    fun update(speeds: List<TileSpeed>) = synchronized(lock) {
        val t = tar() ?: return@synchronized
        val now = nowMs()
        var changed = false
        var unreadable = false
        for (s in speeds) {
            val key = s.segment?.takeIf(SegmentKey::isValid) ?: continue
            if (key in missing) continue
            val edge = entries[key]?.edge ?: run {
                if (unreadable) return@run null
                val found = try {
                    edgeFor(key)
                } catch (e: Exception) {
                    // data.sqlite couldn't be read just now (not open, an SQLite error, closed under us): not a miss,
                    // so the key is looked up again next time. Anything else is a bug and is thrown.
                    if (e !is java.io.IOException && e !is org.privatenav.core.pack.PackDbException && e !is IllegalStateException) throw e
                    unreadable = true
                    return@run null
                }
                if (found == null) {
                    if (missing.size >= MAX_MISSING) missing.clear()
                    missing += key
                }
                found
            } ?: continue
            if (!t.hasEdge(edge)) continue
            val old = entries.put(key, Entry(edge, s.speedKmh, now))
            if (old?.kmh != s.speedKmh) {
                t.write(edge, s.speedKmh)
                t.touch(edge, now / 1000)
                changed = true
            }
        }
        if (changed) done(t, now)
    }

    /** Writes the remembered speed back onto [edges] after something else (the traffic probe) changed them. */
    fun reapply(edges: Set<Long>) = synchronized(lock) {
        val t = tar() ?: return@synchronized
        val now = nowMs()
        val back = entries.values.filter { it.edge in edges }
        if (back.isEmpty()) return@synchronized
        for (e in back) {
            t.write(e.edge, e.kmh)
            t.touch(e.edge, now / 1000)
        }
        done(t, now)
    }

    /** Zeroes every speed last seen more than [EXPIRY_MS] ago. */
    fun expire() = synchronized(lock) {
        val t = tar() ?: return@synchronized
        val now = nowMs()
        val old = entries.filterValues { now - it.fetchedAt > EXPIRY_MS }
        if (old.isEmpty()) return@synchronized
        for ((key, e) in old) {
            t.write(e.edge, null)
            t.touch(e.edge, now / 1000)
            entries.remove(key)
        }
        done(t, now)
    }

    /** Zeroes the whole file (no hub any more, traffic turned off, or the pack's copy is being dropped). */
    fun clear() = synchronized(lock) {
        val t = tar() ?: return@synchronized
        val now = nowMs()
        t.zeroAll()
        entries.clear()
        missing.clear()
        done(t, now)
    }

    private fun done(t: TrafficTar, now: Long) {
        try {
            t.flush()
        } catch (_: java.io.IOException) {
            // The router already sees the change; flushing only bounds what a crash can lose.
        }
        changedSinceMs = now
    }

    companion object {
        /** A speed not seen again in this long is zeroed (spec §7.1, §8.3 rule 2). */
        const val EXPIRY_MS = 900_000L
        private const val MAX_MISSING = 10_000
    }
}
