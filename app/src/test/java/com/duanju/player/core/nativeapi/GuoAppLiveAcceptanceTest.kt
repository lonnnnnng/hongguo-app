package com.duanju.player.core.nativeapi

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** long: 本机注册的接口闭环验收；只记录状态、计数、字节和密钥长度。 */
class GuoAppLiveAcceptanceTest {
    @Test fun registeredKotlinFlowSearchDetailPlaybackAndRange() {
        assumeTrue(System.getenv("HONGGUO_GUOAPP_ACCEPTANCE") == "1")
        val previousDevices = NewApiClient.registeredDevices
        val previousLogger = NewApiClient.diagnosticLogger
        val folder = File("build/reports/guoapp-live").apply { mkdirs() }
        val report = JSONObject()
        try {
            val state = File(folder, "device-private.json")
            NewApiClient.registeredDevices = GuoAppDevices(
                { state.takeIf { it.isFile }?.readText()?.let(GuoAppDevices::decode) },
                { state.writeText(GuoAppDevices.encode(it)); state.setReadable(false, false); state.setReadable(true, true) },
                NewApiClient::registerDevice)
            NewApiClient.diagnosticLogger = { println(it) }
            val pages = JSONArray()
            var cursor: SearchCursor? = null
            var selected: SearchEntry? = null
            repeat(2) { index ->
                val page = NewApiClient.searchPage("重生", cursor)
                assertTrue("search page $index is empty", page.items.isNotEmpty())
                if (selected == null) selected = page.items.first { it.playable }
                pages.put(JSONObject().put("rows", page.items.size).put("hasNext", page.next != null)
                    .put("offset", cursor?.offset ?: 0))
                if (index == 0) assertNotNull("short drama cursor must advance", page.next)
                cursor = page.next
            }
            report.put("search", pages)
            val drama = checkNotNull(selected).drama
            val detail = NewApiClient.detail(drama.id, "", "")
            assertEquals(drama.id, detail.id)
            assertTrue(detail.list.isNotEmpty())
            report.put("detailChapters", detail.list.size).put("detailDate", detail.onlineDate.orEmpty())
            val episode = detail.list.first { !it.disabled }
            val media = NewApiClient.playback(drama.id, episode.vid, deviceId = "", installId = "")
            assertTrue(media.quality > 0 && media.url.startsWith("https://"))
            if (media.encrypted) assertEquals(16, NativeMediaCrypto.deriveKey(checkNotNull(media.spadeA)).size)
            val connection = URL(media.url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 10000; connection.readTimeout = 10000
                connection.setRequestProperty("Range", "bytes=0-65535")
                connection.setRequestProperty("Referer", "https://novel.snssdk.com/")
                assertEquals(206, connection.responseCode)
                val first = connection.inputStream.use { it.readNBytes(65537) }
                assertEquals(65536, first.size)
                assertEquals("ftyp", String(first, 4, 4, Charsets.US_ASCII))
                report.put("media", JSONObject().put("quality", media.quality).put("encrypted", media.encrypted)
                    .put("alternatives", media.alternatives.size).put("status", 206).put("bytes", first.size))
            } finally { connection.disconnect() }
            val home = NewApiClient.home("", "")
            assertTrue("home category must contain dramas", home.items.isNotEmpty())
            report.put("home", JSONObject().put("rows", home.items.size).put("hasMore", home.hasMore))
            if (home.hasMore) {
                val next = NewApiClient.home("", "", offset = home.nextOffset, sessionId = home.sessionId)
                assertTrue(next.items.isNotEmpty())
                report.put("homePage2Rows", next.items.size)
            }
            val ranking = NewApiClient.rankingPage()
            assertTrue("ranking must contain dramas", ranking.items.isNotEmpty())
            report.put("rankingRows", ranking.items.size)
            val seasons = NewApiClient.seasons(drama.id, "", "", detail)
            assertTrue(seasons.any { it.id == drama.id })
            // long: 只记录上线日期是否可用，用于确认系列卡片能展示发布时间。
            val dates = JSONArray()
            seasons.forEach { season ->
                dates.put(JSONObject().put("season", season.season).put("playable", season.playable)
                    .put("hasDate", season.onlineDate != null).put("label", OnlineDates.label(season.onlineDate).orEmpty()))
            }
            report.put("relatedSeasons", seasons.size).put("seasonDates", dates).put("ok", true)
        } finally {
            File(folder, "acceptance-${System.currentTimeMillis()}.json").writeText(report.toString(2))
            NewApiClient.registeredDevices = previousDevices
            NewApiClient.diagnosticLogger = previousLogger
        }
    }
}
