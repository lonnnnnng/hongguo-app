package com.duanju.player.core.nativeapi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HongguoWebTest {
    private fun page(id: String, visible: String, otherVisible: String = "") = """
        <script>window.__ROUTER_DATA__ = {"loaderData":{"detail_page":{"detail_x":{"seriesDetail":{
        "series_id":"$id","series_name":"示例剧","first_visible_time":"$visible"}}},
        "other":{"seriesDetail":{"series_id":"999","first_visible_time":"$otherVisible"}}}};</script>
    """.trimIndent()

    @Test fun readsFirstVisibleTimeOnlyFromMatchingSeries() {
        assertEquals("2026-08-21", HongguoWeb.parse(page("7671966197985856536", "1787306284"), "7671966197985856536"))
    }

    @Test fun rejectsPagesForAnotherSeries() {
        assertNull(HongguoWeb.parse(page("7671966197985856536", "1787306284"), "1111111111111111111"))
        assertNull(HongguoWeb.parse("<html></html>", "7671966197985856536"))
        assertNull(HongguoWeb.parse(page("7671966197985856536", "0"), "7671966197985856536"))
    }
}
