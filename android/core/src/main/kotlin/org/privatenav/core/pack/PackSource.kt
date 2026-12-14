package org.privatenav.core.pack

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.privatenav.core.server.Server
import java.util.Locale

/**
 * Where packs download from: a signed catalog's URL and the only hosts the pack client may contact for it
 * (spec §7.1). Every reference in a catalog or manifest is resolved through [resolve], so a pack host can't
 * send the phone anywhere else.
 */
data class PackSource(
    val catalogUrl: HttpUrl,
    val hosts: Set<String>,
    /** The name the disclosure sheet and What We Send use ("GitHub", a host, or a hub's name). */
    val label: String,
    val kind: Kind,
    /** Plain http to [hosts]; only for a local test source (10.0.2.2, localhost) in debug builds. */
    val allowCleartext: Boolean = false,
) {
    enum class Kind { GITHUB, CUSTOM, HUB }

    /** Resolves a relative or absolute reference; null when the result's host is not in [hosts] or not https. */
    fun resolve(base: HttpUrl, ref: String): HttpUrl? {
        val u = base.resolve(ref) ?: return null
        if (u.host.lowercase(Locale.ROOT) !in hosts) return null
        if (!u.isHttps && !allowCleartext) return null
        if (u.query != null || u.fragment != null || u.username.isNotEmpty() || u.password.isNotEmpty()) return null
        return u
    }

    companion object {
        val GITHUB: PackSource = PackSource(
            catalogUrl = "https://github.com/MidnixhtW/GPS/releases/download/packs/catalog.json".toHttpUrl(),
            hosts = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com"),
            label = "GitHub",
            kind = Kind.GITHUB,
        )

        /** A mirror the user typed: https only (plain http only to a local host when [allowCleartextLocal]). */
        fun custom(url: String, allowCleartextLocal: Boolean = false): PackSource? {
            val u = url.trim().toHttpUrlOrNull() ?: return null
            if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null) return null
            val local = isLocal(u.host)
            if (!u.isHttps && !(allowCleartextLocal && local)) return null
            if (!u.host.contains('.') && !local) return null
            return PackSource(u, setOf(u.host.lowercase(Locale.ROOT)), u.host, Kind.CUSTOM, allowCleartext = !u.isHttps)
        }

        /** The pack mirror a hub advertises (`services.packs`); it must be https on the hub's own host. */
        fun hubMirror(server: Server): PackSource? {
            val u = server.info.services.packs?.toHttpUrlOrNull() ?: return null
            if (!u.isHttps || !u.host.equals(server.host, ignoreCase = true)) return null
            if (u.username.isNotEmpty() || u.query != null || u.fragment != null) return null
            return PackSource(u, setOf(u.host.lowercase(Locale.ROOT)), server.info.name, Kind.HUB)
        }

        private fun isLocal(host: String) = host == "localhost" || host == "10.0.2.2" || host == "127.0.0.1"
    }
}
