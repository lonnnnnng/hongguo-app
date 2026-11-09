package com.duanju.player.core

/** long: 系列关系由接口返回；这里只保留页面数据和季名展示解析，避免按同名标题误合并剧集。 */
object SeriesAggregator {

    // 兼容「第五季」「第六季！」「（第一季）」这几种写法。
    private val SEASON_SUFFIX = Regex(
        "[（(【\\[「《]?\\s*第[一二三四五六七八九十百千零两\\d]+\\s*季\\s*[）)】\\]」》]?\\s*$"
    )
    private val SEASON_NUMBER = Regex(
        "第([一二三四五六七八九十百千零两\\d]+)\\s*季\\s*[）)】\\]」》]?\\s*$"
    )
    private val TRAILING_PUNCT = Regex("[\\s！!。.、,，:：;；·…~～\\-_（(【\\[「《]+$")

    private val DIGITS = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
    )
    private val UNITS = mapOf('十' to 10, '百' to 100, '千' to 1000)

    /** long: 接口关联的一季，保留独立剧 ID 与可播放状态。 */
    data class Season(
        val id: String,
        val title: String,
        val baseTitle: String,
        val season: Int,
        val episodes: Int,
        val type: String,
        val playable: Boolean,
        val cover: String? = null
    )

    /** 剥离「第X季」后缀；没有后缀时返回原标题（基础季）。 */
    fun baseTitle(title: String): String =
        title.replace(SEASON_SUFFIX, "").replace(TRAILING_PUNCT, "").trim()

    /** 解析季号；基础季（无后缀）为 1，无法识别时也按 1 处理。 */
    fun seasonNumber(title: String): Int {
        val raw = SEASON_NUMBER.find(title.trim())?.groupValues?.get(1) ?: return 1
        return parseNumber(raw) ?: 1
    }

    private fun parseNumber(raw: String): Int? {
        raw.toIntOrNull()?.let { return it }
        var total = 0
        var current = 0
        for (ch in raw) {
            DIGITS[ch]?.let { current = it }
            UNITS[ch]?.let { unit ->
                total += (if (current == 0) 1 else current) * unit
                current = 0
            }
        }
        val value = total + current
        return value.takeIf { it > 0 }
    }

}
