package com.duanju.player.core.nativeapi

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Assert.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** long: 仅显式验收时访问上游，普通测试离线运行；原始响应只写忽略的 build 目录。 */
class RankingLiveProbeTest {
    @Test fun allCatalogBoardsAndPagination() {
        assumeTrue(System.getenv("HONGGUO_RANKING_ACCEPTANCE") == "1")
        val previous = NewApiClient.configuredProfile
        val logger = NewApiClient.diagnosticLogger
        val report = JSONArray()
        val folder = File("build/reports/ranking-live").apply { mkdirs() }
        NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        NewApiClient.diagnosticLogger = {}
        try {
            val first = NewApiClient.rankingPage()
            val choices = first.categories.flatMap { c ->
                if (c.boards.isEmpty()) listOf(RankingSelection(c.id, ""))
                else c.boards.map { RankingSelection(c.id, it.id) }
            }
            for (choice in choices) {
                val result = JSONObject().put("category", choice.category).put("board", choice.board)
                try {
                    val page = if (choice == RankingSelection()) first else NewApiClient.rankingPage(choice)
                    result.put("count", page.items.size).put("kinds", JSONArray(page.items.map { it.kind.name }.distinct()))
                        .put("hasMore", page.next != null)
                    page.next?.let {
                        Thread.sleep(500)
                        val second = NewApiClient.rankingPage(choice, it)
                        result.put("page2Count", second.items.size)
                        result.put("emptyRankVersion", it.version.isEmpty())
                    }
                } catch (error: Exception) { result.put("error", error.message) }
                report.put(result)
                File(folder, "report.json").writeText(report.toString(2))
                Thread.sleep(500)
            }
            assertTrue("服务端未返回榜单目录", choices.isNotEmpty())
            for (i in 0 until report.length()) {
                val result = report.getJSONObject(i)
                assertFalse(result.toString(), result.has("error"))
                assertTrue(result.toString(), result.getInt("count") > 0)
                if (result.getBoolean("hasMore")) assertTrue(result.toString(), result.getInt("page2Count") > 0)
            }
        } finally {
            NewApiClient.configuredProfile = previous
            NewApiClient.diagnosticLogger = logger
        }
    }

    @Test fun seriesRankingTargetsResolveToPlayableDetails() {
        assumeTrue(System.getenv("HONGGUO_RANKING_ACCEPTANCE") == "1")
        val previous = NewApiClient.configuredProfile
        val logger = NewApiClient.diagnosticLogger
        NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        NewApiClient.diagnosticLogger = {}
        val report = JSONArray()
        try {
            for (board in listOf("series_album_hot_sc", "series_album_new_rank")) {
                val page = NewApiClient.rankingPage(RankingSelection("series_album", board))
                val item = page.items.first()
                val detail = NewApiClient.detail(checkNotNull(item.seriesId), "", "")
                assertTrue(detail.list.any { !it.disabled })
                report.put(JSONObject().put("board", board).put("targetMatches", detail.id == item.seriesId)
                    .put("episodes", detail.episodes).put("playableEpisodes", detail.list.count { !it.disabled }))
            }
            File("build/reports/ranking-live/series-targets.json").writeText(report.toString(2))
        } finally {
            NewApiClient.configuredProfile = previous
            NewApiClient.diagnosticLogger = logger
        }
    }
}
