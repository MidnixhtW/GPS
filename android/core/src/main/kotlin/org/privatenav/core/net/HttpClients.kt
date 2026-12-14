package org.privatenav.core.net

import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

const val USER_AGENT = "PrivateNav"

/**
 * The one HTTP client of the app. Every request, redirect and connection is checked against [allowlist]:
 * - the DNS resolver refuses unlisted hosts, so no lookup or connection is ever made to them (redirects too);
 * - an application interceptor rejects unlisted hosts before anything else happens;
 * - a network interceptor checks every hop again.
 * No cookies, no cache, a fixed User-Agent, no other identifying header.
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
                .build(),
        )
    }
    val dns = Dns { hostname ->
        if (!allowlist.allows(hostname)) throw BlockedHostException(hostname)
        Dns.SYSTEM.lookup(hostname)
    }
    return (base?.newBuilder() ?: OkHttpClient.Builder())
        .dns(dns)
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

