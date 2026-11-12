package com.duanju.player.core.nativeapi

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnlineDatesTest {
    private val today = "2026-11-13"

    @Test fun readsExplicitTimestampsAndDateText() {
        assertEquals("2025-03-04", OnlineDates.parse(JSONObject().put("first_visible_time", "1741024800"), today))
        assertEquals("2025-03-04", OnlineDates.parse(JSONObject().put("first_visible_time", "1741024800000"), today))
        assertEquals("2025-03-04", OnlineDates.parse(JSONObject().put("online_time", "2025-03-04 10:00:00"), today))
        assertEquals("2025-03-04", OnlineDates.parse(JSONObject().put("publish_date", "2025年3月4日"), today))
    }

    @Test fun resolvesFreshnessLabelsAndIgnoresUnrelatedTimes() {
        val todayRow = JSONObject().put("sub_title_list", org.json.JSONArray().put(JSONObject().put("content", "今日上新")))
        assertEquals(today, OnlineDates.parse(todayRow, today))
        val yesterday = JSONObject().put("sub_title_list", org.json.JSONArray().put(JSONObject().put("content", "昨日上新")))
        assertEquals("2026-11-12", OnlineDates.parse(yesterday, today))
        val dated = JSONObject().put("sub_title_list", org.json.JSONArray().put(JSONObject().put("content", "11-05 上新")))
        assertEquals("2026-11-05", OnlineDates.parse(dated, today))
        assertNull(OnlineDates.parse(JSONObject().put("create_time", "2020-01-01"), today))
        assertNull(OnlineDates.parse(JSONObject().put("first_visible_time", "0"), today))
    }

    @Test fun formatsLabelAndMarksFutureSeasons() {
        assertEquals("03-04 上线", OnlineDates.label("2025-03-04", today))
        assertEquals("12-01 待上线", OnlineDates.label("2026-12-01", today))
        assertNull(OnlineDates.label(null, today))
        assertNull(OnlineDates.label("2025-13-40", today))
    }
}
