package org.privatenav.app.routing

import java.io.Closeable
import java.io.File

/** A Valhalla routing engine: a `/route` request in, its reply out (errors come back as Valhalla error JSON). */
interface ValhallaEngine : Closeable {
    fun route(requestJson: String): String
}

/**
 * valhalla-mobile's actor on a config written by core's LocalValhallaConfig (tile extract in the pack, no `tile_url`).
 * The actor requires an HTTP client for tile fetching; it gets [OfflineValhalla.Offline], which refuses every call
 * without connecting, never the app's OkHttp (spec §4, §15.2). Native code: checked on a device (VERIFY-v2.md).
 */
class MobileValhallaEngine(configFile: File) : ValhallaEngine by OfflineValhalla(configFile.absolutePath)
