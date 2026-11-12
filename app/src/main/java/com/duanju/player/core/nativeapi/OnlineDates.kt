package com.duanju.player.core.nativeapi

import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/** long: 系列上线时间来自 first_visible_time 或卡片“上新”标签，统一成 yyyy-MM-dd 再展示。 */
internal object OnlineDates {
    private val china: TimeZone = TimeZone.getTimeZone("GMT+08:00")
    private val FULL = Regex("(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})")
    private val MONTH_DAY = Regex("(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?")
    // long: 按服务端已知字段从精确到宽泛尝试；热度/创建时间不等于上线时间，不能拿来顶替。
    private val FIELDS = listOf(
        "first_visible_time", "online_time", "online_date", "onlineDate",
        "publish_time", "publish_date", "release_date", "issue_date"
    )

    fun today(): String = format(Calendar.getInstance(china))

    fun parse(row: JSONObject, today: String = today()): String? {
        for (key in FIELDS) {
            val value = row.opt(key)?.toString()?.trim().orEmpty()
            if (value.isEmpty() || value.equals("null", true)) continue
            epoch(value)?.let { return it }
            full(value)?.let { return it }
        }
        for (label in DramaMetadata.labels(row.opt("sub_title_list"))) {
            when {
                label.contains("今日上新") -> return today
                label.contains("昨日上新") -> return shift(today, -1)
                label.contains("上新") -> monthDay(label)?.let { return it }
            }
        }
        return null
    }

    /** MM-DD 上线；日期晚于今天显示“待上线”。没有可用日期时不显示。 */
    fun label(value: String?, today: String = today()): String? {
        val parts = value?.trim()?.split('-')?.takeIf { it.size == 3 } ?: return null
        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null
        if (year !in 2000..2100 || month !in 1..12 || day !in 1..31) return null
        val suffix = if (value >= today) "待上线" else "上线"
        return "%02d-%02d %s".format(month, day, suffix)
    }

    /** long: 网页详情 first_visible_time 是秒/毫秒时间戳，按中国时区取日期。 */
    fun fromEpoch(value: String): String? = epoch(value.trim())

    private fun epoch(value: String): String? {
        if (!value.all(Char::isDigit) || value.length !in 9..13) return null
        var stamp = value.toLongOrNull() ?: return null
        if (stamp <= 0L) return null
        if (stamp > 100_000_000_000L) stamp /= 1000
        val calendar = Calendar.getInstance(china).apply { timeInMillis = stamp * 1000 }
        val year = calendar.get(Calendar.YEAR)
        if (year !in 2000..2100) return null
        return format(calendar)
    }

    private fun full(value: String): String? {
        val match = FULL.find(value) ?: return null
        return compose(
            match.groupValues[1].toIntOrNull(),
            match.groupValues[2].toIntOrNull(),
            match.groupValues[3].toIntOrNull()
        )
    }

    private fun monthDay(value: String): String? {
        val match = MONTH_DAY.find(value) ?: return null
        return compose(
            Calendar.getInstance(china).get(Calendar.YEAR),
            match.groupValues[1].toIntOrNull(),
            match.groupValues[2].toIntOrNull()
        )
    }

    private fun compose(year: Int?, month: Int?, day: Int?): String? {
        if (year == null || year !in 2000..2100 || month == null || month !in 1..12 || day == null || day !in 1..31) return null
        return "%04d-%02d-%02d".format(year, month, day)
    }

    private fun shift(date: String, days: Int): String {
        val parts = date.split('-').mapNotNull(String::toIntOrNull)
        if (parts.size != 3) return date
        val calendar = Calendar.getInstance(china).apply {
            clear()
            set(parts[0], parts[1] - 1, parts[2])
            add(Calendar.DAY_OF_MONTH, days)
        }
        return format(calendar)
    }

    private fun format(calendar: Calendar): String = "%04d-%02d-%02d".format(
        calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
}
