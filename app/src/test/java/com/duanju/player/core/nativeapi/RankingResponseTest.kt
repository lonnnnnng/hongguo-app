package com.duanju.player.core.nativeapi

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RankingResponseTest {
    @Test fun cursorRequiresBoundedForwardProgressAndSession() {
        val choice = RankingSelection()
        val cursor = RankingCursor(choice, 10, "s", "", "", emptyList())
        for (offset in listOf(10, 10000, 10001)) {
            val page = RankingResponse.parse(JSONObject("""{"has_more":true,"next_offset":$offset,"session_id":"s","cell_view":{"cell_data":[]}}"""), choice, cursor)
            assertEquals(offset == 10000, page.next != null)
        }
        assertNull(RankingResponse.parse(JSONObject("""{"has_more":true,"next_offset":10,"cell_view":{"cell_data":[]}}"""), choice, null).next)
    }
    @Test fun duplicateAndEmptyPagesKeepAdvancingCursor() {
        val choice = RankingSelection()
        val cursor = RankingCursor(choice, 10, "s", "", "1", listOf("video:1"))
        for (rows in listOf("[]", """[{"video_data":[{"series_id":"1","title":"重复","episode_cnt":2}]}]""")) {
            val page = RankingResponse.parse(JSONObject("""{"has_more":true,"next_offset":20,"session_id":"s",
                "cell_view":{"cell_data":$rows}}"""), choice, cursor)
            assertTrue(page.items.isEmpty()); assertEquals(20, page.next!!.offset)
            assertEquals(listOf("video:1"), page.next!!.shownIds)
        }
    }
    @Test fun rankingPanelKeepsServerChineseGroupsAndTreatsEmptyTotalIdAsASelection() {
        val data = JSONObject(javaClass.getResourceAsStream("/ranking/filter-catalog.json")!!.bufferedReader().use { it.readText() })
        val total = RankingResponse.parse(data, RankingSelection(), null)
        val board = total.categories.first().boards.first { it.id == RankingSelection().board }
        assertEquals(listOf("综合", "时代背景", "主题情节", "角色设定"), board.filterGroups.map { it.name })
        assertEquals(listOf("总榜", "女频", "男频"), board.filterGroups.first().options.map { it.name })
        assertEquals("", total.selectedFilter)

        assertEquals(listOf(3, 6, 35, 18), board.filterGroups.map { it.options.size })
        val comic = total.categories.first { it.id == "comic_series_rank" }.boards.first { it.id == "comic_series_hot_rank" }
        assertEquals(listOf("综合", "时代背景", "主题情节", "角色设定", "画风"), comic.filterGroups.map { it.name })
        assertTrue(total.categories.first { it.id == "ai_playlet" }.boards.all { it.filterGroups.isEmpty() })
        val rows = data.getJSONObject("cell_view").getJSONObject("cell_selector").getJSONObject("outer_row")
            .getJSONArray("items").getJSONObject(0).getJSONObject("sub_cell_selector").getJSONObject("outer_row")
            .getJSONArray("items").getJSONObject(1).getJSONObject("panel_selector").getJSONArray("inner_rows")
        for (r in 0 until rows.length()) {
            val items = rows.getJSONObject(r).getJSONArray("items")
            for (i in 0 until items.length()) items.getJSONObject(i).apply {
                put("is_selected", optString("selector_item_id") == "cate_37")
            }
        }
        assertEquals("cate_37", RankingResponse.parse(data, RankingSelection(panelFilter = "cate_37"), null).selectedFilter)
        assertNull(RankingResponse.parse(data, RankingSelection("character", ""), null).selectedFilter)
    }

    @Test fun capturedCatalogIncludesAllThirtyThreeDestinations() {
        val raw = javaClass.getResourceAsStream("/ranking/catalog.json")!!.bufferedReader().use { it.readText() }
        val categories = RankingResponse.parse(JSONObject(raw), RankingSelection(), null).categories
        assertEquals(listOf("all", "series_album", "comic_series_rank", "human", "ai_playlet", "character", "ranklist_celebrity"), categories.map { it.id })
        assertEquals(33, categories.sumOf { it.boards.size.coerceAtLeast(1) })
        assertEquals(setOf("剧星榜", "星光榜"), categories.last().boards.map { it.name }.toSet())
    }
    @Test fun selectorCatalogUsesServerNamesAndKeepsPeopleAndSeriesDistinct() {
        val data = JSONObject("""{"cell_view":{"cell_selector":{"outer_row":{"items":[
          {"selector_item_id":"all","show_name":"全部","sub_cell_selector":{"outer_row":{"items":[{"selector_item_id":"ranklist_hot_sc","show_name":"推荐榜"}]}}},
          {"selector_item_id":"character","show_name":"角色"},
          {"selector_item_id":"ranklist_celebrity","show_name":"演员","sub_cell_selector":{"outer_row":{"items":[{"selector_item_id":"ranklist_actor_fans","show_name":"星光榜"}]}}}
        ]}},"cell_data":[]}}""")
        val page = RankingResponse.parse(data, RankingSelection(), null)
        assertEquals(listOf("全部", "角色", "演员"), page.categories.map { it.name })
        assertEquals("ranklist_actor_fans", page.categories.last().boards.single().id)
        assertTrue(page.categories[1].boards.isEmpty())
    }

    @Test fun seriesUsesExplicitJumpTargetAndUpcomingNeverOpensAsPlayableEpisode() {
        val series = RankingResponse.parse(JSONObject("""{"cell_view":{"cell_data":[{"video_data":[
          {"series_id":"123","title":"系列剧","episode_cnt":20,"jump_schema":"dragon8662://videoDetail?video_series_id=999&source=4"},
          {"series_id":"456","title":"异常目标","episode_cnt":30,"jump_schema":"https://example.invalid/?video_series_id=999"}
        ]}]}}"""), RankingSelection("series_album", "series_album_hot_sc"), null)
        assertEquals("999", series.items[0].seriesId)
        assertTrue(series.items[0].playable)
        assertNull(series.items[1].seriesId)
        assertFalse(series.items[1].playable)
        val reserve = RankingResponse.parse(JSONObject("""{"cell_view":{"cell_data":[{"video_data":[
          {"series_id":"123","title":"未上线剧","episode_cnt":0,"secondary_info_list":[{"content":"100万人预约"},{"content":"预计11月15日上线"}]}]}]}}"""),
            RankingSelection("all", "ranklist_subscribe"), null).items.single()
        assertEquals(RankingEntry.Kind.UPCOMING, reserve.kind)
        assertEquals("预约", reserve.label)
        assertFalse(reserve.playable)
        assertTrue(reserve.description.contains("预计11月15日上线"))
    }

    @Test fun personIdsStayStringsAndAreNotPlayableSeriesIds() {
        val person = RankingResponse.parse(JSONObject("""{"cell_view":{"cell_data":[{"ugc_user_data":[{
          "user_info":{"user_id":"9876543210123456789","base_info":{"user_name":"角色名","user_avatar":"https://img.invalid/a"}},
          "rec_text_item":{"RecommendText":"1860万星光"},"intro":"角色介绍","sub_title_list":[{"content":"近期翻牌31次"}]
        }]}]}}"""), RankingSelection("character", ""), null).items.single()
        assertEquals("person:9876543210123456789", person.id)
        assertEquals(RankingEntry.Kind.PERSON, person.kind)
        assertNull(person.seriesId)
        assertFalse(person.playable)
        assertEquals("1860万星光", person.metric)
        assertEquals("人物", person.label)
    }

    @Test fun rankingCardsKeepHeatTypeRolesSynopsisAndSecondaryStatsSeparate() {
        val page = RankingResponse.parse(JSONObject("""{"cell_view":{"cell_data":[{"video_data":[{
          "series_id":"123","title":"榜单短剧","cover":"https://img.invalid/a.jpg","episode_cnt":220,
          "rec_text_item":{"RecommendText":"9839万热度"},"tag_info":{"text":"新剧"},
          "sub_title_list":[{"content":"漫剧","data_type":32},{"content":"玄幻","data_type":3},
            {"content":"姜月初","data_type":23},{"content":"百花宗主","data_type":23}],
          "video_desc":"以妖魔之血为墨，为天下立传。",
          "secondary_info_list":[{"content":"173.5万收藏"},{"content":"440.7万次点赞"}],
          "sub_title":"玄幻·全220集"
        }]}]}}"""), RankingSelection(), null)
        val entry = page.items.single()
        assertEquals("9839万热度", entry.metric)
        assertEquals("漫剧 · 玄幻 · 姜月初 · 百花宗主", entry.subtitle)
        assertEquals("以妖魔之血为墨，为天下立传。", entry.description)
        assertEquals(listOf("173.5万收藏", "440.7万次点赞"), entry.tags)
        assertEquals("新剧", entry.label)
    }

    @Test fun emptyRankVersionIsValidAndDuplicatePagesDoNotRepeatRanks() {
        val choice = RankingSelection("all", "ranklist_hot_sc")
        val first = RankingResponse.parse(JSONObject("""{"has_more":true,"next_offset":10,"session_id":"session","rank_version":"", "cell_view":{"cell_data":[{"video_data":[
          {"series_id":"1","title":"剧1","episode_cnt":10},{"series_id":"2","title":"剧2","episode_cnt":10}
        ]}]}}"""), choice, null)
        assertNotNull(first.next)
        assertEquals("", first.next!!.version)
        val second = RankingResponse.parse(JSONObject("""{"has_more":true,"next_offset":20,"session_id":"session","rank_version":"", "cell_view":{"cell_data":[{"video_data":[
          {"series_id":"2","title":"重复","episode_cnt":10},{"series_id":"3","title":"剧3","episode_cnt":10}
        ]}]}}"""), choice, first.next)
        assertEquals(3, second.items.single().rank)
        assertEquals("1,2,3", second.next!!.filterIds)
        assertEquals(choice, second.next!!.selection)
    }
}
