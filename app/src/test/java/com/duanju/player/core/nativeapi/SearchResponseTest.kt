package com.duanju.player.core.nativeapi

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SearchResponseTest {
    private fun row(id: String = "123") = JSONObject("""{"series_id":"$id","title":"示例剧","episode":true,"episode_cnt":38,
      "score":"8.1","rec_text":"4760万热度","play_cnt":7193676,"video_desc":"备用简介",
      "video_detail":{"series_intro":"完整剧情简介","episode_right_text":"更新到第38集","series_status":0},
      "tag_info":{"text":"爆剧"},"rec_tags":[{"content":"追更榜 No.1"},{"content":"165.3万收藏"}]}""")
        .put("category_schema", """[{"name":"恋爱","schema":"unknown://ignored"},{"name":"古代"},{"name":"恋爱"}]""")

    private fun tab(rows: JSONArray) = JSONObject().put("tab_type", 11).put("data", rows)
        .put("has_more", true).put("next_offset", 6).put("search_id", "opaque-session").put("passback", "6")
    private fun parse(tab: JSONObject, cursor: SearchCursor? = null) = SearchResponse.parse(
        JSONObject().put("search_tabs", JSONArray().put(tab)), "词", cursor)
    private fun cell(vararg rows: JSONObject) = JSONObject().put("video_data", JSONArray(rows.toList()))

    @Test fun expandsSeriesCellsAndUsesNestedMetadataWithoutAdditionalDetailCalls() {
        val embedded = JSONObject().put("cell_data", JSONArray().put(cell(row("456"))))
        val result = parse(tab(JSONArray().put(cell(row()).put("subscribe_items", JSONObject.NULL)).put(JSONObject().put("lynx_data", embedded.toString()))
            .put(cell(row()))))
        assertEquals(listOf("123", "456"), result.items.map { it.drama.id })
        val first = result.items.first()
        assertEquals("完整剧情简介", first.drama.subTitle)
        assertEquals("恋爱 · 古代", first.drama.category)
        assertEquals("4760万热度", first.drama.hotValue)
        assertEquals(7193676L, first.drama.playCount)
        assertEquals("爆剧", first.drama.tag)
        assertEquals("更新到第38集", first.episodeText)
        assertEquals("追更榜 No.1", first.recommendation)
        assertEquals(6, result.next!!.offset)
        assertTrue(first.playable)
    }

    @Test fun excludesClipsAndReservationsButKeepsDisabledSeriesAsNonPlayable() {
        val disabled = row("555").put("disable_play", true)
        val page = parse(tab(JSONArray().put(cell(row("0"), row("111").put("episode", false),
            row("222").put("episode_cnt", 0), disabled))
            .put(JSONObject().put("subscribe_items", JSONArray()).put("cell_data", JSONArray().put(cell(row("333")))))))
        assertEquals(listOf("555"), page.items.map { it.drama.id })
        assertFalse(page.items.single().playable)
        assertTrue(page.items.single().episodeText.contains("暂不可播放"))
    }

    @Test fun emptyFilteredPageRetainsAdvancingCursorAndBrokenCursorRequiresRestart() {
        val source = tab(JSONArray().put(cell(row("0"))))
        val first = parse(source)
        assertTrue(first.items.isEmpty())
        assertEquals(6, first.next!!.offset)
        val stalled = parse(source, first.next)
        assertNull(stalled.next)
        assertTrue(stalled.restartRequired)
        val missing = parse(tab(JSONArray()).put("search_id", JSONObject.NULL))
        assertTrue(missing.restartRequired)
        assertNull(missing.next)
        val end = parse(tab(JSONArray()).put("has_more", false))
        assertFalse(end.restartRequired)
        assertNull(end.next)
    }

    @Test fun optionalBadMetadataDoesNotRemoveOtherwiseValidSeries() {
        val minimal = row().put("score", "0.0").put("category_schema", "malformed")
            .put("rec_text", JSONObject.NULL).put("tag_info", JSONObject.NULL).put("rec_tags", JSONObject.NULL)
            .put("video_detail", JSONObject.NULL).put("recommend_reason_list", """{"tag_info":{"text":"新剧"},"rec_tags":[{"content":"10万收藏"}]}""")
        val result = parse(tab(JSONArray().put(cell(minimal)))).items.single()
        assertEquals("备用简介", result.drama.subTitle)
        assertEquals("", result.drama.category)
        assertEquals("", result.drama.score)
        assertEquals("", result.drama.hotValue)
        assertEquals("38集", result.episodeText)
        assertEquals("10万收藏", result.recommendation)
        assertEquals("新剧", result.drama.tag)
    }

    @Test fun shortDramaTabUsesSeriesFieldsAndAdvancesNativeTenItemOffset() {
        val source = JSONObject().put("tab_type", 29).put("has_more", true).put("search_id", "short-session")
            .put("data", JSONArray().put(cell(JSONObject().put("series_id_str", "123").put("series_title", "短剧名称")
                .put("series_cover", "https://img.invalid/a.jpg").put("episode_cnt", 30).put("series_intro", "简介"))))
        val first = parse(source)
        assertEquals("短剧名称", first.items.single().drama.title)
        assertEquals("简介", first.items.single().drama.subTitle)
        assertEquals(10, first.next!!.offset)
        assertEquals("10", first.next!!.passback)
        source.remove("search_id")
        assertEquals(20, parse(source, first.next).next!!.offset)
    }
}
