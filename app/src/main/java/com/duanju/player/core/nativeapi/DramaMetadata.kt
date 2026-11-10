package com.duanju.player.core.nativeapi

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** long: 展示文案只从已知字段读取，分类中的 schema、推荐中的链接均不执行。 */
internal object DramaMetadata {
    fun text(row: JSONObject?, key: String): String = if (row == null || row.isNull(key)) "" else row.optString(key).trim()
    fun array(value: Any?): JSONArray? = when (value) {
        is JSONArray -> value
        is String -> runCatching { JSONArray(value) }.getOrNull()
        else -> null
    }
    fun labels(value: Any?, key: String = "content"): List<String> {
        val rows = array(value) ?: return emptyList()
        return (0 until rows.length()).mapNotNull { i ->
            when (val item = rows.opt(i)) {
                is String -> item.trim()
                is JSONObject -> text(item, key)
                else -> null
            }?.takeIf { it.isNotBlank() }
        }.distinct()
    }
    fun reason(row: JSONObject): JSONObject? = runCatching { JSONObject(text(row, "recommend_reason_list")) }.getOrNull()
    fun categories(row: JSONObject): List<String> = labels(row.opt("category_schema"), "name")
    fun score(row: JSONObject): String = text(row, "score").takeIf { (it.toDoubleOrNull() ?: 0.0) in 0.1..10.0 }.orEmpty()
    fun count(value: Long): String = when {
        value >= 100_000_000 -> String.format(Locale.ROOT, "%.1f", value / 100_000_000.0).removeSuffix(".0") + "亿"
        value >= 10_000 -> String.format(Locale.ROOT, "%.1f", value / 10_000.0).removeSuffix(".0") + "万"
        else -> value.toString()
    }

    fun detailStats(video: JSONObject): List<String> {
        val labels = labels(video.opt("rec_tags")) + labels(video.opt("secondary_infos")) +
            labels(video.opt("series_sub_title_list"))
        // long: 优先使用接口已格式化的收藏/点赞文案；缺失才用同一剧级计数，不累加分集点赞来冒充总数。
        return buildList {
            val collect = labels.firstOrNull { it.contains("收藏") && !it.contains("榜") }
            val likes = labels.firstOrNull { it.contains("点赞") }
            if (collect != null) add(collect)
            else video.optLong("followed_cnt").takeIf { it > 0 }?.let { add("${count(it)}收藏") }
            if (likes != null) add(likes)
            else video.optLong("digg_cnt").takeIf { it > 0 }?.let { add("${count(it)}次点赞") }
            labels.firstOrNull { it.contains("榜") }?.let(::add)
        }.distinct()
    }

    fun detailScore(video: JSONObject): String = score(video).ifBlank {
        (labels(video.opt("secondary_infos")) + labels(video.opt("series_sub_title_list")))
            .firstOrNull { it.startsWith("评分") }?.removePrefix("评分")?.trim()
            ?.takeIf { (it.toDoubleOrNull() ?: 0.0) in 0.1..10.0 }.orEmpty()
    }

    fun detailHeat(video: JSONObject): String {
        val label = labels(video.opt("series_sub_title_list")).firstOrNull { it.contains("热度") }.orEmpty()
        if (label.startsWith("红果热度值")) return label.removePrefix("红果热度值").trim() + "热度"
        if (label.isNotBlank()) return label
        return video.optLong("hot_score").takeIf { it > 0 }?.let { "${count(it)}热度" }.orEmpty()
    }
}
