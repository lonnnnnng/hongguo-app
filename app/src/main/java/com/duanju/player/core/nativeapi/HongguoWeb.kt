package com.duanju.player.core.nativeapi

import java.net.HttpURLConnection
import java.net.URL

/**
 * long: 上线时间取原项目所用的网页详情 SSR 数据：seriesDetail.first_visible_time。
 * 接口返回的系列列表不带日期，只有网页详情有，按季逐页读取。
 */
internal object HongguoWeb {
    private const val BASE = "https://hongguoduanju.com"
    private const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val WINDOW = 40_000
    private val SERIES_DETAIL = Regex("\"seriesDetail\"\\s*:")
    private val FIRST_VISIBLE = Regex("\"first_visible_time\"\\s*:\\s*\"?(\\d{9,13})\"?")

    fun releaseDate(seriesId: String, timeoutMs: Int = 8000): String? {
        if (!seriesId.matches(Regex("[0-9]{1,24}"))) return null
        val connection = NewApiClient.openConnection(URL("$BASE/detail?series_id=$seriesId"))
        return try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", UA)
            connection.setRequestProperty("Referer", "$BASE/")
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode != 200) null
            else connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                val collected = java.io.ByteArrayOutputStream()
                var total = 0
                while (total < MAX_BYTES) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    collected.write(buffer, 0, read)
                    total += read
                }
                // long: 整页统一按 UTF-8 解码，避免在块边界截断多字节字符。
                parse(String(collected.toByteArray(), Charsets.UTF_8), seriesId)
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    /** long: 只接受属于本剧的 seriesDetail 块，避免页面推荐位或其它剧的日期被误用。 */
    fun parse(body: String, seriesId: String): String? {
        val start = SERIES_DETAIL.find(body)?.range?.first ?: return null
        val block = body.substring(start, minOf(body.length, start + WINDOW))
        if (!block.contains("\"series_id\":\"$seriesId\"")) return null
        val raw = FIRST_VISIBLE.find(block)?.groupValues?.get(1) ?: return null
        return OnlineDates.fromEpoch(raw)
    }
}
