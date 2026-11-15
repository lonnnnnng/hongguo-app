package com.duanju.player

import com.duanju.player.core.nativeapi.SearchSuggestion
import com.duanju.player.core.nativeapi.SearchSuggestions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsTest {

    @Test fun parsesRootListAndKeepsOnlySearchableTypes() {
        val body = """
            {"suggest_list":[
              {"name":"全球死考：刚下刑场你让我去考试一季","word_type":"short_play_name"},
              {"name":"归路电视剧","word_type":"common_query"},
              {"name":"古装","word_type":"short_play_category"},
              {"name":"归晓","word_type":"short_play_role"},
              {"name":"归路续篇","word_type":"title"},
              {"name":"王凯沐归路开机","word_type":"video_topic"}
            ]}
        """.trimIndent()
        val items = SearchSuggestions.parse(body)
        assertEquals(listOf("全球死考：刚下刑场你让我去考试一季", "归路电视剧", "古装"), items.map { it.name })
        assertEquals(listOf("短剧", "热搜", "题材"), items.map { it.label })
    }

    @Test fun fallsBackToDataListAndDeduplicatesIgnoringCase() {
        val body = """{"data":{"suggest_list":[
            {"name":"Drama","word_type":"short_play_name"},
            {"name":"drama","word_type":"common_query"},
            {"name":"归路","word_type":"actor_name"}
        ]}}"""
        val items = SearchSuggestions.parse(body)
        assertEquals(listOf("Drama", "归路"), items.map { it.name })
    }

    @Test fun respectsLimitAndCollapsesWhitespace() {
        val rows = (1..15).joinToString(",") { """{"name":"剧  目$it","word_type":"short_play_name"}""" }
        val items = SearchSuggestions.parse("""{"suggest_list":[$rows]}""", limit = 5)
        assertEquals(5, items.size)
        assertEquals("剧 目1", items.first().name)
    }

    @Test fun returnsEmptyForInvalidOrEmptyPayload() {
        assertTrue(SearchSuggestions.parse("not json").isEmpty())
        assertTrue(SearchSuggestions.parse("""{"suggest_list":[]}""").isEmpty())
        assertTrue(SearchSuggestions.parse("{\"suggest_list\":[{\"name\":\"  \",\"word_type\":\"short_play_name\"}]}").isEmpty())
        assertTrue(SearchSuggestions.parse("{\"suggest_list\":[{\"name\":\"x\",\"word_type\":\"unknown\"}]}").isEmpty())
    }

    @Test fun labelsActorsAndPlayRoles() {
        assertEquals("演员", SearchSuggestion("甲", "actor_name").label)
        assertEquals("演员", SearchSuggestion("乙", "short_play_actor").label)
        assertEquals("短剧", SearchSuggestion("丙", "short_play_name").label)
    }
}
