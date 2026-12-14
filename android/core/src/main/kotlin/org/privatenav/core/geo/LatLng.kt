package org.privatenav.core.geo

import kotlinx.serialization.Serializable

@Serializable
data class LatLng(val lat: Double, val lon: Double)
