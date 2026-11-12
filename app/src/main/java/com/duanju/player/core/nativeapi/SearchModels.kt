package com.duanju.player.core.nativeapi

import com.duanju.player.core.DirectClient.HomeDrama
import org.json.JSONArray
import org.json.JSONObject

/** long: 搜索会话仅属于一个关键词，续页必须整体沿用服务器返回的上下文。 */
data class SearchCursor(val keyword: String, val offset: Int, val searchId: String, val passback: String)
data class SearchEntry(val drama: HomeDrama, val episodeText: String = "", val recommendation: String = "",
    val playable: Boolean = true)
data class SearchPage(val items: List<SearchEntry>, val next: SearchCursor? = null, val restartRequired: Boolean = false)

internal object SearchResponse {
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()
    private fun array(value: Any?): JSONArray? = when (value) {
        is JSONArray -> value
        is String -> runCatching { JSONArray(value) }.getOrNull()
        else -> null
    }
    private fun flag(value: Any?): Boolean = value?.toString() in setOf("true", "1")
    private fun texts(rows: JSONArray?, key: String): List<String> = (0 until (rows?.length() ?: 0))
        .mapNotNull { rows?.optJSONObject(it)?.text(key)?.takeIf(String::isNotBlank) }.distinct()

    fun parse(doc: JSONObject, keyword: String, cursor: SearchCursor?): SearchPage {
        val tabs = doc.optJSONArray("search_tabs") ?: doc.optJSONObject("data")?.optJSONArray("search_tabs")
            ?: throw NewApiClient.ApiException("新版搜索缺少 search_tabs", NewApiClient.ApiException.Kind.STRUCTURE)
        val tab = (0 until tabs.length()).mapNotNull { tabs.optJSONObject(it) }
            .firstOrNull { it.optInt("tab_type", -1) == 29 }
            ?: (0 until tabs.length()).mapNotNull { tabs.optJSONObject(it) }.firstOrNull { it.optInt("tab_type", -1) == 11 }
            ?: return SearchPage(emptyList())
        val found = linkedMapOf<String, SearchEntry>()
        fun visit(node: Any?, depth: Int) {
            if (depth > 32) throw NewApiClient.ApiException("搜索卡片层级过深", NewApiClient.ApiException.Kind.STRUCTURE)
            when (node) {
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
                is JSONObject -> {
                    // long: 预约容器中的预告也可能带 video_data，不能把其中的 ID 当成整剧详情入口。
                    if (node.optJSONArray("subscribe_items") != null) return
                    node.optJSONArray("video_data")?.let { rows ->
                        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { row ->
                            entry(row)?.let { found.putIfAbsent(it.drama.id, it) }
                        }
                    }
                    // long: 只沿已知内容容器展开，避免把统计字段或嵌套详情里的视频重复当作搜索结果。
                    visit(node.opt("cell_data"), depth + 1)
                    visit(node.opt("data"), depth + 1)
                    val lynx = node.text("lynx_data")
                    if (lynx.startsWith("{")) runCatching { JSONObject(lynx) }.getOrNull()?.let { visit(it, depth + 1) }
                }
            }
        }
        visit(tab.optJSONArray("data"), 0)
        val more = flag(tab.opt("has_more"))
        val nativeTab = tab.optInt("tab_type", -1) == 29
        val offset = tab.optInt("next_offset", if (nativeTab && more) (cursor?.offset ?: 0) + 10 else -1)
        val searchId = tab.text("search_id").ifBlank { if (nativeTab) cursor?.searchId.orEmpty() else "" }
        val passback = tab.text("passback").ifBlank { if (nativeTab) offset.toString() else "" }
        // long: 一页可展开多季，也可能只有非短剧内容，游标推进与可见卡片数量无关。
        val valid = offset in 1..10000 && offset > (cursor?.offset ?: 0) && searchId.isNotBlank() && passback.isNotBlank()
        return SearchPage(found.values.toList(),
            if (more && valid) SearchCursor(keyword, offset, searchId, passback) else null,
            restartRequired = more && !valid)
    }

    private fun entry(row: JSONObject): SearchEntry? {
        val detail = row.optJSONObject("video_detail")
        val id = row.text("series_id_str").ifBlank { row.text("series_id") }.ifBlank { detail?.text("series_id_str").orEmpty() }
        val episodes = row.optInt("episode_cnt").takeIf { it > 0 }
            ?: detail?.optInt("episode_cnt", 0)?.takeIf { it > 0 } ?: 0
        // long: 综合搜索混有单集视频；正数系列 ID、集数和未被明确否定的 episode 才可进入整剧详情。
        if (!id.matches(Regex("[0-9]{1,24}")) || id.all { it == '0' } || episodes <= 0 ||
            (row.has("episode") && !row.isNull("episode") && !flag(row.opt("episode")))) return null
        val title = row.text("title").ifBlank { row.text("series_title") }.ifBlank { detail?.text("series_title").orEmpty() }
        if (title.isBlank()) return null
        val reason = runCatching { JSONObject(row.text("recommend_reason_list")) }.getOrNull()
        val tag = row.optJSONObject("tag_info")?.text("text").orEmpty()
            .ifBlank { reason?.optJSONObject("tag_info")?.text("text").orEmpty() }
        val categories = texts(array(row.opt("category_schema")), "name")
            .ifEmpty { texts(array(detail?.opt("category_schema")), "name") }
        val recTags = texts(row.optJSONArray("rec_tags"), "content")
            .ifEmpty { texts(reason?.optJSONArray("rec_tags"), "content") }
        val collection = recTags.firstOrNull { it.contains("收藏") && !it.contains("榜") }.orEmpty()
        val recommendation = recTags.firstOrNull { it.contains("榜") }.orEmpty().ifBlank { collection }
        val score = row.text("score").takeIf { (it.toDoubleOrNull() ?: 0.0) in 0.1..10.0 }.orEmpty()
        val playable = !flag(row.opt("disable_play")) && !flag(detail?.opt("disable_play"))
        val episodeText = detail?.text("episode_right_text").orEmpty().ifBlank {
            when (detail?.optInt("series_status", -1) ?: row.optInt("series_status", -1)) {
                1 -> "共${episodes}集"
                0 -> "已更新${episodes}集"
                else -> "${episodes}集"
            }
        }
        return SearchEntry(HomeDrama(
            id, title, episodes,
            row.text("cover").ifBlank { row.text("series_cover") }.ifBlank { detail?.text("series_cover").orEmpty() }.ifBlank { null },
            score, row.optLong("play_cnt", row.optLong("play_count", 0)).coerceAtLeast(0),
            tag.ifBlank { null }, null,
            detail?.text("series_intro").orEmpty().ifBlank { row.text("series_intro") }.ifBlank { row.text("video_desc") },
            row.optInt("content_type", 0), row.text("rec_text"),
            categories.take(3).joinToString(" · ").ifBlank { row.text("category") }, 0
        ), if (playable) episodeText else "暂不可播放 · $episodeText".trimEnd(' ', '·'), recommendation, playable)
    }
}
