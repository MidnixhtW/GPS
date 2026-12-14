package org.privatenav.core.net

import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.security.KeyStore
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit

const val USER_AGENT = "PrivateNav"

/**
 * The one HTTP client of the app. Every request, redirect and connection is checked against [allowlist]:
 * - the DNS resolver refuses unlisted hosts, so no lookup or connection is ever made to them (redirects too);
 * - an application interceptor rejects unlisted hosts before anything else happens;
 * - a network interceptor checks every hop again.
 * No cookies, no cache, a fixed User-Agent, no other identifying header. Conditional headers (If-None-Match,
 * If-Modified-Since) are stripped too, so a server can't use ETags as a per-install cookie.
 */
fun privateNavHttpClient(allowlist: HostAllowlist, base: OkHttpClient? = null): OkHttpClient {
    val guard = Interceptor { chain ->
        val host = chain.request().url.host
        if (!allowlist.allows(host)) throw BlockedHostException(host)
        chain.proceed(chain.request())
    }
    val headers = Interceptor { chain ->
        chain.proceed(
            chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .removeHeader("Cookie")
                .removeHeader("If-None-Match")
                .removeHeader("If-Modified-Since")
                .build(),
        )
    }
    return (base?.newBuilder() ?: OkHttpClient.Builder())
        .dns(guardedDns(allowlist))
        .cookieJar(CookieJar.NO_COOKIES)
        .cache(null)
        .addInterceptor(guard)
        .addInterceptor(headers)
        .addNetworkInterceptor(guard)
        .addNetworkInterceptor(headers)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()
}


/** A resolver that refuses unlisted hosts before any lookup (ruling 6), then asks [delegate]. */
fun guardedDns(allowlist: HostAllowlist, delegate: Dns = Dns.SYSTEM): Dns = Dns { hostname ->
    if (!allowlist.allows(hostname)) throw BlockedHostException(hostname)
    delegate.lookup(hostname)
}

/**
 * Clients for submissions (speed items, votes, reports), one per request, so no two submissions and no
 * submission and route/tile request can be joined by the server (privacy rule 5):
 * - a private connection pool that keeps nothing idle, HTTP/1.1 only and `Connection: close`, so a
 *   connection is never reused;
 * - a fresh TLS context per client, so no TLS session from another submission can be resumed. Its session
 *   cache is set to the JSSE minimum (size 1, timeout 1 s), not disabled: 0 means "unlimited" in JSSE. The
 *   per-client context is what prevents resumption; the small cache only limits what one client keeps.
 * The same host allowlist (DNS guard and interceptors) applies.
 */
class SubmitHttp(private val allowlist: HostAllowlist, private val base: OkHttpClient? = null) {
    @Volatile var lastSessionCacheSize: Int = -1
        private set

    fun newClient(): OkHttpClient {
        val tm = defaultTrustManager()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        ctx.clientSessionContext?.let {
            it.sessionCacheSize = 1
            it.sessionTimeout = 1
            lastSessionCacheSize = it.sessionCacheSize
        }
        val close = Interceptor { chain -> chain.proceed(chain.request().newBuilder().header("Connection", "close").build()) }
        return privateNavHttpClient(allowlist, base).newBuilder()
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .protocols(listOf(Protocol.HTTP_1_1))
            .sslSocketFactory(ctx.socketFactory, tm)
            .addNetworkInterceptor(close)
            .retryOnConnectionFailure(false)
            .build()
    }

    private fun defaultTrustManager(): X509TrustManager {
        val f = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        f.init(null as KeyStore?)
        return f.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}
