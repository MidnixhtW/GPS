package org.privatenav.core.services

import org.privatenav.core.geo.LatLng
import org.privatenav.core.pack.InstalledPack
import org.privatenav.core.pack.PackRegistry
import org.privatenav.core.server.Server

/** Where the base map comes from: an installed pack, a server's style, or nothing yet (spec §7.5). */
sealed interface MapSource {
    data class Local(val pack: InstalledPack) : MapSource
    data class Remote(val styleUrl: String) : MapSource
    data object None : MapSource
}

/**
 * The pack under [center] wins. Outside every pack: the serving server's style when its area holds the center,
 * else the last pack shown (or the newest), else the serving server's style, else nothing.
 */
fun chooseMap(packs: PackRegistry, center: LatLng?, lastPackId: String?, serving: Server?): MapSource {
    if (center != null) packs.packAt(center)?.let { return MapSource.Local(it) }
    val remote = serving?.info?.services?.tiles
    if (remote != null && center != null && serving.coverage.contains(center)) return MapSource.Remote(remote)
    val last = packs.packs.firstOrNull { it.id == lastPackId } ?: newest(packs)
    if (last != null) return MapSource.Local(last)
    if (remote != null) return MapSource.Remote(remote)
    return MapSource.None
}

private fun newest(packs: PackRegistry): InstalledPack? = packs.packs.maxByOrNull { it.manifest.builtAt }
