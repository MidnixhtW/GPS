package org.privatenav.core.places

import kotlinx.serialization.Serializable
import org.privatenav.core.geo.LatLng

enum class PlaceKind { HOME, WORK, FAVORITE, RECENT }

@Serializable
data class Place(val id: String, val name: String, val detail: String?, val at: LatLng, val kind: PlaceKind)
