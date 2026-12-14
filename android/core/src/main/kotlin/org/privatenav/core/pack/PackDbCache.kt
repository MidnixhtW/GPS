package org.privatenav.core.pack

import java.io.Closeable
import java.io.File

/**
 * One open [PackDb] per installed pack version for one file role ("search", "data"). Asked with the packs installed
 * now, it opens new versions and closes those no longer installed. A file that can't be opened is left out (and not
 * tried again for that version: an installed version's files never change).
 */
class PackDbCache(private val role: String, private val opener: (File) -> PackDb = PackDb::open) : Closeable {
    private val open = HashMap<String, PackDb?>()

    @Synchronized
    fun current(packs: List<InstalledPack>): List<PackDb> {
        val keys = packs.associateBy { "${it.id}@${it.version}" }
        (open.keys - keys.keys).forEach { k -> open.remove(k)?.close() }
        return keys.mapNotNull { (k, p) ->
            open.getOrPut(k) {
                try {
                    opener(p.file(role))
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    @Synchronized
    override fun close() {
        open.values.forEach { it?.close() }
        open.clear()
    }
}
