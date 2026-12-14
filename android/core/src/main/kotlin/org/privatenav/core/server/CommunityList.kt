package org.privatenav.core.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.privatenav.core.geo.Coverage

/** One entry of the community server list bundled into the app (never downloaded). */
@Serializable
data class CommunityEntry(
    val name: String,
    val address: String,
    val area: String,
    val coverage: JsonObject,
    /** "full" (routes, map, search, hub) or "hub" (reports and speeds only); entries from before v2 are full. */
    val kind: String = "full",
) {
    val parsedCoverage: Coverage? get() = Coverage.parse(coverage)

    val isHubOnly: Boolean get() = kind == "hub"
}

/** Parses the bundled list; entries that don't decode or whose coverage doesn't parse are dropped. */
fun parseCommunityList(json: String): List<CommunityEntry> {
    val array = try {
        ServerJson.parseToJsonElement(json) as? JsonArray ?: return emptyList()
    } catch (_: Exception) {
        return emptyList()
    }
    return array.mapNotNull { element ->
        try {
            ServerJson.decodeFromJsonElement(CommunityEntry.serializer(), element)
        } catch (_: Exception) {
            null
        }
    }.filter { it.parsedCoverage != null }
}

