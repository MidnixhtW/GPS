package org.privatenav.app.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class GpsLocationProviderTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private fun loc(provider: String, lat: Double) = Location(provider).apply { latitude = lat; longitude = 1.0; time = 1 }

    @Test fun gpsOnlyProvider() = runBlocking {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val shadow = shadowOf(lm)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadow.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadow.setLastKnownLocation(LocationManager.GPS_PROVIDER, loc(LocationManager.GPS_PROVIDER, 10.0))
        shadow.setLastKnownLocation(LocationManager.NETWORK_PROVIDER, loc(LocationManager.NETWORK_PROVIDER, 20.0))
        val p = GpsLocationProvider(app)
        assertEquals(10.0, p.lastLocation()!!.latitude, 0.0)
        assertTrue(p.gpsEnabled.value)

        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        assertNull(p.lastLocation())
        assertFalse(p.gpsEnabled.value)
    }

    @Test fun noPermissionNoLocation() = runBlocking {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val shadow = shadowOf(lm)
        shadow.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadow.setLastKnownLocation(LocationManager.GPS_PROVIDER, loc(LocationManager.GPS_PROVIDER, 10.0))
        assertNull(GpsLocationProvider(app).lastLocation())
    }
}
