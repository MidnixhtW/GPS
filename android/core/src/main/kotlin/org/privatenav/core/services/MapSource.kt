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
 * Spec §7.3: when any pack is installed the map is always a pack, so a pack-covered view never asks a server for
 * tiles: the pack under [center] (the camera center), else the last pack shown (or the newest). With no pack:
 * the serving server's style, else nothing.
 */
fun chooseMap(packs: PackRegistry, center: LatLng?, lastPackId: String?, serving: Server?): MapSource {
    if (!packs.isEmpty) {
        if (center != null) packs.packAt(center)?.let { return MapSource.Local(it) }
        (packs.packs.firstOrNull { it.id == lastPackId } ?: newest(packs))?.let { return MapSource.Local(it) }
    }
    return serving?.info?.services?.tiles?.let { MapSource.Remote(it) } ?: MapSource.None
}

private fun newest(packs: PackRegistry): InstalledPack? = packs.packs.maxByOrNull { it.manifest.builtAt }
