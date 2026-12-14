package org.privatenav.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CommunityListTest {
    @Test fun communityListDropsBadCoverage() = assertEquals(
        1,
        parseCommunityList(
            """[{"name":"A","address":"https://a.example","area":"A","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}},
                {"name":"B","address":"https://b.example","area":"B","coverage":{"type":"Point","coordinates":[0,0]}}]""",
        ).size,
    )

    @Test fun bundledListParses() {
        val list = parseCommunityList(File("../../servers/community.json").readText())
        assertTrue(list.isNotEmpty())
        assertTrue(list.first().parsedCoverage!!.contains(org.privatenav.core.geo.LatLng(33.749, -84.388)))
    }

    @Test fun kindDefaultsFull() {
        val list = parseCommunityList(
            """[{"name":"A","address":"https://a.example","area":"A","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}},
                {"name":"H","address":"https://h.example","area":"H","kind":"hub","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}},
                {"name":"F","address":"https://f.example","area":"F","kind":"full","coverage":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]]]}}]""",
        )
        assertEquals(listOf("full", "hub", "full"), list.map { it.kind })
        assertEquals(listOf(false, true, false), list.map { it.isHubOnly })
    }

    @Test fun garbageIsEmpty() = assertEquals(0, parseCommunityList("{nope").size)
}
