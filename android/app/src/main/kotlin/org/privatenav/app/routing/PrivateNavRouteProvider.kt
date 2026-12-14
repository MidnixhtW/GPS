package org.privatenav.app.routing

import com.stadiamaps.ferrostar.core.CustomRouteProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteAdapter
import uniffi.ferrostar.RouteRequest
import uniffi.ferrostar.UserLocation
import uniffi.ferrostar.Waypoint
import uniffi.ferrostar.WellKnownRouteProvider
import java.io.IOException

class NoRouterException : IOException("no routing server")

open class RouteHttpException(val code: Int, message: String = "routing server answered $code") : IOException(message)

/**
 * Asks the user's server for routes (Valhalla `/route`). Options are read on every call, so reroutes always
 * carry the current closures and avoid settings. Uses the app's single allowlisted HTTP client.
 */
class PrivateNavRouteProvider(
    private val http: OkHttpClient,
    private val endpoint: () -> String?,
    private val optionsJson: (stopCount: Int) -> String,
) : CustomRouteProvider {

    override suspend fun getRoutes(userLocation: UserLocation, waypoints: List<Waypoint>): List<Route> {
        val url = endpoint() ?: throw NoRouterException()
        val adapter = RouteAdapter.fromWellKnownRouteProvider(
            WellKnownRouteProvider.Valhalla(url, "auto", optionsJson(waypoints.size)),
        )
        try {
            val request = adapter.generateRequest(userLocation, waypoints) as? RouteRequest.HttpPost
                ?: throw IOException("unexpected route request kind")
            val bytes = withContext(Dispatchers.IO) {
                val builder = Request.Builder().url(request.url)
                    .post(request.body.toRequestBody("application/json".toMediaType()))
                request.headers.forEach { (k, v) -> if (!k.equals("User-Agent", true)) builder.header(k, v) }
                http.newCall(builder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw RouteHttpException(resp.code)
                    resp.body.bytes()
                }
            }
            return adapter.parseResponse(bytes)
        } finally {
            adapter.destroy()
        }
    }
}
