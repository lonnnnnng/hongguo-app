package com.duanju.player.core.nativeapi

import java.net.URI
import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONObject

/** long: 剧种、榜型、题材共同确定请求身份，不能把总榜或另一题材的游标带入续页。 */
data class RankingSelection(val category: String = "all", val board: String = "ranklist_hot_play_sc",
    val panelFilter: String = "")
data class RankingBoard(val id: String, val name: String, val description: String = "",
    val filterGroups: List<RankingFilterGroup> = emptyList())
data class RankingCategory(val id: String, val name: String, val boards: List<RankingBoard>)
data class RankingFilterOption(val id: String, val name: String)
data class RankingFilterGroup(val id: String, val name: String, val options: List<RankingFilterOption>)
data class RankingCursor(val selection: RankingSelection, val offset: Int, val session: String,
    val version: String, val filterIds: String, val shownIds: List<String>)
data class RankingEntry(
    val id: String, val title: String, val cover: String?, val rank: Int,
    val metric: String, val subtitle: String, val description: String,
    val seriesId: String? = null, val episodes: Int = 0,
    val kind: Kind = Kind.DRAMA, val playable: Boolean = true,
    val tags: List<String> = emptyList(), val label: String = ""
) {
    enum class Kind { DRAMA, UPCOMING, SERIES, PERSON }
}
data class RankingPage(val items: List<RankingEntry>, val categories: List<RankingCategory>,
    val next: RankingCursor?, val description: String = "",
    val filterGroups: List<RankingFilterGroup> = emptyList(), val selectedFilter: String? = null)

internal object RankingResponse {
    private val idPattern = Regex("[A-Za-z0-9_]{1,80}")
    private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else
        (0 until length()).mapNotNull { optJSONObject(it) }
    private fun lines(row: JSONObject, key: String) = row.optJSONArray(key).objects()
        .map { it.text("content") }.filter(String::isNotBlank).distinct().joinToString(" · ")

    private fun filters(board: JSONObject): Pair<List<RankingFilterGroup>, String?> {
        val rows = board.optJSONObject("panel_selector")?.optJSONArray("inner_rows") ?: return emptyList<RankingFilterGroup>() to null
        var selected: String? = null
        val groups = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val name = row.text("row_name")
            val type = row.text("type")
            val options = row.optJSONArray("items").objects().mapNotNull { option ->
                val id = option.text("selector_item_id")
                val optionName = option.text("show_name")
                // long: 空 ID 的“总榜”是有效重置项；无名称的空槽才忽略，不能依赖中文分组名判断。
                if (optionName.isBlank() || (id.isNotEmpty() && !id.matches(idPattern))) null else {
                    if (option.optBoolean("is_selected")) selected = id
                    RankingFilterOption(id, optionName)
                }
            }.distinctBy { it.id }
            if (name.isBlank() || options.isEmpty()) null else RankingFilterGroup(type.ifBlank { name }, name, options)
        }
        return groups to selected
    }

    fun parse(data: JSONObject, selection: RankingSelection, cursor: RankingCursor?): RankingPage {
        val cell = data.optJSONObject("cell_view")
            ?: throw NewApiClient.ApiException("榜单内容结构异常", NewApiClient.ApiException.Kind.STRUCTURE)
        var selectedFilter: String? = null
        val categories = cell.optJSONObject("cell_selector")?.optJSONObject("outer_row")?.optJSONArray("items")
            .objects().mapNotNull { category ->
                val id = category.text("selector_item_id")
                val name = category.text("show_name")
                if (!id.matches(idPattern) || name.isBlank()) return@mapNotNull null
                val boards = category.optJSONObject("sub_cell_selector")?.optJSONObject("outer_row")
                    ?.optJSONArray("items").objects().mapNotNull { row ->
                        val board = row.text("selector_item_id")
                        if (!board.matches(idPattern) || row.text("show_name").isBlank()) null
                        else {
                            val (groups, selected) = filters(row)
                            if (id == selection.category && board == selection.board) selectedFilter = selected
                            RankingBoard(board, row.text("show_name"), row.text("sub_title"), groups)
                        }
                    }.distinctBy { it.id }
                RankingCategory(id, name, boards)
            }.distinctBy { it.id }
        val filterGroups = categories.firstOrNull { it.id == selection.category }?.boards
            ?.firstOrNull { it.id == selection.board }?.filterGroups.orEmpty()
        val found = LinkedHashMap<String, RankingEntry>()
        val filterIds = cursor?.filterIds.orEmpty().split(',').filter(String::isNotBlank).toMutableList()
        val shown = cursor?.shownIds.orEmpty().toMutableList()
        for (container in cell.optJSONArray("cell_data").objects()) {
            for (row in container.optJSONArray("video_data").objects()) {
                val sourceId = row.text("series_id")
                if (!sourceId.matches(Regex("[0-9]{1,24}"))) continue
                filterIds += sourceId
                // long: 系列榜的 series_id 常指最新季，jump_schema 才是用户点击的系列入口，不能混用。
                val target = if (selection.category == "series_album") seriesTarget(row.text("jump_schema")) else sourceId
                val id = "video:$sourceId"
                if (id in shown || id in found) continue
                val episodes = row.optInt("episode_cnt")
                val upcoming = selection.board.endsWith("subscribe") || episodes == 0
                val kind = when { upcoming -> RankingEntry.Kind.UPCOMING
                    selection.category == "series_album" -> RankingEntry.Kind.SERIES
                    else -> RankingEntry.Kind.DRAMA }
                val reason = DramaMetadata.reason(row)
                val secondary = DramaMetadata.labels(row.opt("secondary_info_list"))
                    .ifEmpty { DramaMetadata.labels(reason?.opt("secondary_info_list")) }
                val subtitle = DramaMetadata.labels(row.opt("sub_title_list"))
                    .ifEmpty { DramaMetadata.labels(reason?.opt("sub_title_list")) }.joinToString(" · ")
                    .ifBlank { row.text("sub_title") }.ifBlank { DramaMetadata.categories(row).take(4).joinToString(" · ") }
                val label = DramaMetadata.text(row.optJSONObject("tag_info"), "text")
                    .ifBlank { DramaMetadata.text(reason?.optJSONObject("tag_info"), "text") }
                val metric = DramaMetadata.text(row.optJSONObject("rec_text_item"), "RecommendText")
                    .ifBlank { DramaMetadata.text(reason?.optJSONObject("rec_text_item"), "RecommendText") }
                    .ifBlank { row.text("rec_text") }
                // long: 简介与统计标签分别展示；预约剧仍优先保留上线说明，不能把期待值改名为热度。
                val description = row.text("video_desc").ifBlank { DramaMetadata.text(row.optJSONObject("video_detail"), "series_intro") }
                    .ifBlank { if (upcoming) secondary.joinToString(" · ") else "" }
                found[id] = RankingEntry(id, row.text("title").ifBlank { "未命名短剧" }, row.text("cover").ifBlank { null },
                    row.optInt("rank").takeIf { it > 0 } ?: shown.size + found.size + 1,
                    metric, subtitle, description, target, episodes, kind,
                    !upcoming && target != null && row.opt("disable_play")?.toString() !in setOf("true", "1"),
                    secondary.filter { it != metric && !description.contains(it) },
                    label.ifBlank { if (upcoming) "预约" else if (kind == RankingEntry.Kind.SERIES) "系列剧" else "" })
            }
            for (row in container.optJSONArray("ugc_user_data").objects()) {
                val user = row.optJSONObject("user_info") ?: continue
                val base = user.optJSONObject("base_info") ?: continue
                val sourceId = user.text("user_id").ifBlank { base.text("user_id") }
                if (sourceId.isBlank()) continue
                val id = "person:$sourceId"
                filterIds += sourceId
                if (id in shown || id in found) continue
                found[id] = RankingEntry(id, base.text("user_name"), base.text("user_avatar").ifBlank { null },
                    row.optInt("rank").takeIf { it > 0 } ?: shown.size + found.size + 1,
                    row.optJSONObject("rec_text_item")?.text("RecommendText").orEmpty(),
                    lines(row, "sub_title_list"), row.text("intro"), kind = RankingEntry.Kind.PERSON, playable = false, label = "人物")
            }
        }
        shown += found.keys
        val nextOffset = data.optInt("next_offset", cell.optInt("next_offset", cursor?.offset ?: 0))
        val session = data.text("session_id").ifBlank { cell.text("session_id") }
        val version = data.text("rank_version").ifBlank { cell.text("rank_version") }
        val filters = data.text("filter_ids").ifBlank { filterIds.distinct().joinToString(",") }
        // long: 推荐榜/角色榜可合法返回空 rank_version，保留空值即可，不能因此砍掉全部续页。
        val more = data.optBoolean("has_more", cell.optBoolean("has_more")) &&
            nextOffset > (cursor?.offset ?: 0) && session.isNotBlank() && found.isNotEmpty()
        val next = if (more) RankingCursor(selection, nextOffset, session, version, filters, shown) else null
        val description = categories.firstOrNull { it.id == selection.category }?.boards
            ?.firstOrNull { it.id == selection.board }?.description.orEmpty()
        return RankingPage(found.values.toList(), categories, next, description, filterGroups, selectedFilter)
    }

    private fun seriesTarget(schema: String): String? = runCatching {
        val uri = URI(schema)
        if (uri.scheme != "dragon8662" || uri.host != "videoDetail") return null
        uri.rawQuery.orEmpty().split('&').map { it.split('=', limit = 2) }
            .firstOrNull { it[0] == "video_series_id" }?.getOrNull(1)
            ?.let { URLDecoder.decode(it, "UTF-8") }?.takeIf { it.matches(Regex("[0-9]{1,24}")) }
    }.getOrNull()
}
