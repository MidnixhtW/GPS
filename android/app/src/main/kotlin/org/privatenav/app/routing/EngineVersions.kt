package org.privatenav.app.routing

/**
 * The routing engine the app bundles. valhalla-mobile 0.6.6 builds Valhalla from its `src/valhalla` submodule, which
 * at the 0.6.6 tag is commit a919bb6 = Valhalla's 3.9.2 release (checked 2026-12-14; owner-proxy log). The installer
 * refuses packs whose tiles come from another Valhalla major.minor. EngineVersionTest fails when either pin moves.
 */
object EngineVersions {
    const val VALHALLA_MOBILE = "0.6.6"
    const val VALHALLA = "3.9.2"
}
