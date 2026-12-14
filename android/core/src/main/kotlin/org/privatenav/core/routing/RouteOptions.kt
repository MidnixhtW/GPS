package org.privatenav.core.routing

import kotlinx.serialization.Serializable

@Serializable
data class RouteOptions(val avoidTolls: Boolean = false, val avoidHighways: Boolean = false, val avoidFerries: Boolean = false)
