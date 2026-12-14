package org.privatenav.core.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.privatenav.core.net.HostAllowlist
import org.privatenav.core.net.privateNavHttpClient
import java.io.IOException

sealed interface CheckResult {
    data class Found(val server: Server) : CheckResult
    data object Unreachable : CheckResult
    data object NotPrivateNav : CheckResult
    data object InvalidAddress : CheckResult
}

/**
 * Checks one server address. Each check runs on a client that may contact only that address's host,
 * so checking a server contacts no one else. [base] must be a client without an allowlist of its own
 * (its settings, e.g. timeouts, are reused).
 */
class Discovery(private val base: OkHttpClient, private val allowCleartextLocal: Boolean = false) {

    fun normalize(address: String): String? {
        val trimmed = address.trim().trimEnd('/')
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val withScheme = when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.contains("://") -> return null
            else -> "https://$trimmed"
        }
        val url = withScheme.toHttpUrlOrNull() ?: return null
        if (url.encodedPath != "/" || url.query != null || url.fragment != null) return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        if (!url.isHttps && !(allowCleartextLocal && isLocal(url.host))) return null
        if (!url.host.contains('.') && !isLocal(url.host)) return null
        val defaultPort = if (url.isHttps) 443 else 80
        val port = if (url.port == defaultPort) "" else ":${url.port}"
        return "${url.scheme}://${url.host}$port"
    }

    suspend fun check(address: String): CheckResult = withContext(Dispatchers.IO) {
        val normalized = normalize(address) ?: return@withContext CheckResult.InvalidAddress
        val url = "$normalized/.well-known/private-nav".toHttpUrlOrNull() ?: return@withContext CheckResult.InvalidAddress
        val client = privateNavHttpClient(HostAllowlist.single(url.host), base)
        val body = try {
            client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { resp ->
                if (resp.code >= 500) return@withContext CheckResult.Unreachable
                if (!resp.isSuccessful) return@withContext CheckResult.NotPrivateNav
                val source = resp.body.source()
                val buf = Buffer()
                while (buf.size <= MAX_BODY && source.read(buf, 8_192) != -1L) Unit
                if (buf.size > MAX_BODY) return@withContext CheckResult.NotPrivateNav
                buf.readUtf8()
            }
        } catch (_: IOException) {
            return@withContext CheckResult.Unreachable
        }
        val info = try {
            ServerJson.decodeFromString(ServerInfo.serializer(), body)
        } catch (_: Exception) {
            return@withContext CheckResult.NotPrivateNav
        }
        // Hub-only servers (no routing service) are accepted from Task 40 on; until then a server must be full.
        if (info.services.routing == null) return@withContext CheckResult.NotPrivateNav
        val services = listOfNotNull(info.services.routing, info.services.tiles, info.services.search, info.services.segments, info.services.places, info.services.packs)
        // The bundle contract: the phone never contacts anyone but the server's own host (no CDN, no public
        // geocoder), so every service URL must be on exactly that host.
        if (services.any { !serviceUrlOk(it, url.host) }) return@withContext CheckResult.NotPrivateNav
        val server = Server.from(normalized, info) ?: return@withContext CheckResult.NotPrivateNav
        CheckResult.Found(server)
    }

    private fun serviceUrlOk(s: String, serverHost: String): Boolean {
        val u: HttpUrl = s.toHttpUrlOrNull() ?: return false
        if (!u.host.equals(serverHost, ignoreCase = true)) return false
        return u.isHttps || (allowCleartextLocal && isLocal(u.host))
    }

    private fun isLocal(host: String) = host == "localhost" || host == "10.0.2.2" || host == "127.0.0.1"

    companion object {
        const val MAX_BODY = 1L shl 20
    }
}
