package com.duanju.player.core.nativeapi

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import org.junit.Test

/** long: 显式验收才访问上游；报告仅保留字段覆盖和统计文案，不保存身份或动态地址。 */
class MetadataLiveAcceptanceTest {
    @Test fun rankingAndDetailsExposeMetadata() {
        assumeTrue(System.getenv("HONGGUO_METADATA_ACCEPTANCE") == "1")
        val previous = NewApiClient.configuredProfile
        val logger = NewApiClient.diagnosticLogger
        NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        NewApiClient.diagnosticLogger = {}
        val report = JSONArray()
        try {
            val choices = listOf(RankingSelection(), RankingSelection("all", "ranklist_hot_sc"),
                RankingSelection("all", "ranklist_subscribe"), RankingSelection("character", ""),
                RankingSelection("series_album", "series_album_hot_sc"))
            for (choice in choices) {
                val page = NewApiClient.rankingPage(choice)
                assertTrue(page.items.isNotEmpty())
                val result = JSONObject().put("category", choice.category).put("board", choice.board)
                    .put("count", page.items.size).put("withSynopsis", page.items.count { it.description.isNotBlank() })
                    .put("withSubtitle", page.items.count { it.subtitle.isNotBlank() })
                    .put("withStats", page.items.count { it.tags.isNotEmpty() }).put("withLabel", page.items.count { it.label.isNotBlank() })
                report.put(result)
                if (choice == RankingSelection()) {
                    assertTrue(page.items.any { it.tags.any { tag -> tag.contains("收藏") } })
                    assertTrue(page.items.any { it.tags.any { tag -> tag.contains("点赞") } })
                    for (item in page.items.take(2)) {
                        Thread.sleep(500)
                        val detail = NewApiClient.detail(checkNotNull(item.seriesId), "", "")
                        assertTrue(detail.subTitles.isNotEmpty())
                        assertTrue(detail.hotValue.isNotBlank())
                        report.put(JSONObject().put("detail", true).put("categoryCount", detail.subTitles.size)
                            .put("episodeText", detail.episodeText).put("heat", detail.hotValue).put("scorePresent", detail.score.isNotBlank())
                            .put("stats", JSONArray(detail.stats)).put("rolesPresent", detail.roles.isNotBlank()).put("label", detail.label))
                    }
                }
                Thread.sleep(500)
            }
        } finally {
            File("build/reports/metadata-live/report.json").apply { parentFile?.mkdirs(); writeText(report.toString(2)) }
            NewApiClient.configuredProfile = previous
            NewApiClient.diagnosticLogger = logger
        }
    }
}
