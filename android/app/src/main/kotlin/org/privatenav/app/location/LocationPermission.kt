package org.privatenav.app.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** What the user granted. Android 12+ lets them pick Approximate, which is not enough to guide. */
enum class LocationAccess { PRECISE, APPROXIMATE, NONE }

object LocationPermission {
    fun access(context: Context): LocationAccess = when {
        granted(context) -> LocationAccess.PRECISE
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ->
            LocationAccess.APPROXIMATE
        else -> LocationAccess.NONE
    }

    fun granted(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    val requestSet: Array<String>
        get() = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
}
