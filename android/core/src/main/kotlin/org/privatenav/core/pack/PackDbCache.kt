package org.privatenav.core.pack

import java.io.Closeable
import java.io.File

/**
 * One open [PackDb] per installed pack version for one file role ("search", "data"). Asked with the packs installed
 * now, it opens new versions and closes those no longer installed. A file that can't be opened is left out and tried
 * again on the next call, so a re-import of the same version is picked up without a restart.
 */
class PackDbCache(private val role: String, private val opener: (File) -> PackDb = PackDb::open) : Closeable {
    private val open = HashMap<String, PackDb>()

    private fun key(p: InstalledPack) = "${p.id}@${p.version}"

    @Synchronized
    fun current(packs: List<InstalledPack>): List<PackDb> {
        retain(packs)
        return packs.mapNotNull { p ->
            open[key(p)] ?: try {
                opener(p.file(role)).also { open[key(p)] = it }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** [p]'s database, opened if need be, without closing any other; null when it can't be opened (tried again next call). */
    @Synchronized
    fun of(p: InstalledPack): PackDb? = open[key(p)] ?: try {
        opener(p.file(role)).also { open[key(p)] = it }
    } catch (_: Exception) {
        null
    }

    /** Closes the databases of versions not in [packs] (deleted or replaced), opening nothing. */
    @Synchronized
    fun retain(packs: List<InstalledPack>) {
        val live = packs.map(::key).toSet()
        (open.keys - live).forEach { k -> open.remove(k)?.close() }
    }

    @Synchronized
    override fun close() {
        open.values.forEach { it.close() }
        open.clear()
    }
}
