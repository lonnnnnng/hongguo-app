package com.duanju.player.core.nativeapi

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** long: 显式运行才访问上游；仅保存计数和字段覆盖，避免落盘身份、内容 ID 或动态会话。 */
class SearchLiveAcceptanceTest {
    @Test fun bundledProfileParsesThreeSearchPages() {
        assumeTrue(System.getenv("HONGGUO_SEARCH_ACCEPTANCE") == "1")
        val oldProfile = NewApiClient.configuredProfile
        val oldLogger = NewApiClient.diagnosticLogger
        NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        NewApiClient.diagnosticLogger = {}
        val report = JSONArray()
        try {
            var cursor: SearchCursor? = null
            repeat(3) { index ->
                val page = NewApiClient.searchPage("持械入宋", cursor)
                val counts = JSONObject()
                val keys = listOf("score", "category", "hot", "episodeStatus", "synopsis", "recommendation", "playCount")
                page.items.forEach { item ->
                    val values = listOf(item.drama.score, item.drama.category, item.drama.hotValue,
                        item.episodeText, item.drama.subTitle, item.recommendation, item.drama.playCount.toString())
                    keys.zip(values).forEach { (key, value) -> if (value.isNotBlank() && value != "0") counts.put(key, counts.optInt(key) + 1) }
                }
                report.put(JSONObject().put("page", index + 1).put("offset", cursor?.offset ?: 0)
                    .put("itemCount", page.items.size).put("fieldCounts", counts)
                    .put("hasNext", page.next != null).put("restartRequired", page.restartRequired))
                assertTrue("搜索第${index + 1}页没有整剧结果", page.items.isNotEmpty())
                assertTrue("搜索第${index + 1}页字段未解析", page.items.any {
                    it.drama.score.isNotBlank() && it.drama.category.isNotBlank() &&
                        it.drama.hotValue.isNotBlank() && it.drama.subTitle.isNotBlank()
                })
                if (index < 2) assertNotNull("搜索游标未推进", page.next)
                cursor = page.next
                Thread.sleep(500)
            }
            File("build/reports/search-live/final-acceptance.json").apply {
                parentFile?.mkdirs()
                writeText(report.toString(2))
            }
        } finally {
            NewApiClient.configuredProfile = oldProfile
            NewApiClient.diagnosticLogger = oldLogger
        }
    }
}
