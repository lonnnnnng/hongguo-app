package com.duanju.player.core.nativeapi

import org.json.JSONObject

/**
 * long: 搜索联想走未签名的公开接口，返回词条与类型；类型用于列表右侧的小标签。
 */
data class SearchSuggestion(val name: String, val type: String) {
    val label: String
        get() = when (type) {
            "actor_name", "short_play_actor" -> "演员"
            "short_play_category" -> "题材"
            "common_query" -> "热搜"
            else -> "短剧"
        }
}

object SearchSuggestions {
    const val LIMIT = 10

    // long: 只保留能落到短剧搜索结果上的类型；title/video_topic 等词条在 tab_type=29 下通常无结果。
    private val TYPES = setOf("short_play_name", "short_play_category", "common_query", "actor_name", "short_play_actor")

    fun parse(body: String, limit: Int = LIMIT): List<SearchSuggestion> {
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return emptyList()
        val rows = root.optJSONArray("suggest_list")
            ?: root.optJSONObject("data")?.optJSONArray("suggest_list")
            ?: return emptyList()
        val result = ArrayList<SearchSuggestion>(minOf(limit, rows.length()))
        val seen = HashSet<String>()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val type = row.optString("word_type")
            if (type !in TYPES) continue
            val name = row.optString("name").trim().replace(Regex("\\s+"), " ")
            if (name.isEmpty() || name.length > 60) continue
            if (!seen.add(name.lowercase())) continue
            result += SearchSuggestion(name, type)
            if (result.size == limit) break
        }
        return result
    }
}
