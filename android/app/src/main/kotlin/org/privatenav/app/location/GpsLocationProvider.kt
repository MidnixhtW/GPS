package org.privatenav.app.location

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.stadiamaps.ferrostar.core.location.NavigationLocationProviding
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import org.privatenav.core.geo.LatLng

/**
 * Location from the phone's own GPS only (LocationManager.GPS_PROVIDER). Never the fused or network
 * providers: on Google phones those are run by Google's location service.
 */
class GpsLocationProvider(context: Context) : NavigationLocationProviding {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val _gpsEnabled = MutableStateFlow(isEnabled())
    val gpsEnabled: StateFlow<Boolean> = _gpsEnabled.asStateFlow()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refreshEnabled()
    }

    init {
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(receiver, filter)
        }
    }

    private val _fixes = MutableStateFlow<LatLng?>(null)

    /** The newest fix from [locationUpdates], kept in memory only. */
    var lastFix: LatLng?
        get() = _fixes.value
        internal set(v) { _fixes.value = v } // tests stand in for a fix

    /** [lastFix] as a flow (memory only). */
    val fixes: StateFlow<LatLng?> = _fixes.asStateFlow()

    fun refreshEnabled() {
        _gpsEnabled.value = isEnabled()
    }

    private fun isEnabled(): Boolean = try {
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (_: Exception) {
        false
    }

    @SuppressLint("MissingPermission")
    override suspend fun lastLocation(): Location? {
        refreshEnabled()
        if (!_gpsEnabled.value || !LocationPermission.granted(appContext)) return null
        return try {
            manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        } catch (_: SecurityException) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    override fun locationUpdates(intervalMillis: Long): Flow<Location> = callbackFlow {
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                lastFix = LatLng(location.latitude, location.longitude)
                trySend(location)
            }
            override fun onProviderEnabled(provider: String) = refreshEnabled()
            override fun onProviderDisabled(provider: String) = refreshEnabled()
        }
        if (LocationPermission.granted(appContext)) {
            try {
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMillis, 0f, listener, Looper.getMainLooper())
            } catch (_: SecurityException) {
                // Permission revoked: emit nothing.
            } catch (_: IllegalArgumentException) {
                // No GPS hardware: emit nothing.
            }
        }
        awaitClose { manager.removeUpdates(listener) }
    }
}
