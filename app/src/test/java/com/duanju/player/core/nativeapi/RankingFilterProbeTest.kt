package com.duanju.player.core.nativeapi

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** long: 用生产请求方法验收筛选和续页；选中态不一致必须失败，不能只凭 HTTP 成功认定生效。 */
class RankingFilterProbeTest {
    @Test fun probePanelSelectors() {
        assumeTrue(System.getenv("HONGGUO_FILTER_PROBE") == "1")
        val oldProfile = NewApiClient.configuredProfile
        val oldLogger = NewApiClient.diagnosticLogger
        NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        NewApiClient.diagnosticLogger = {}
        val report = JSONArray()
        val output = File("build/reports/ranking-filter-acceptance/report.json").apply { parentFile?.mkdirs() }
        try {
            val choices = listOf(RankingSelection(), RankingSelection(panelFilter = "cate_37"),
                RankingSelection(panelFilter = "cate_1013"), RankingSelection(panelFilter = "gender_female"),
                RankingSelection("human", "human_hot_play", "cate_37"))
            val seenResults = mutableMapOf<RankingSelection, List<String>>()
            for (choice in choices) {
                var cursor: RankingCursor? = null
                val firstIds = mutableSetOf<String>()
                repeat(if (choice == RankingSelection(panelFilter = "cate_37")) 2 else 1) { pageIndex ->
                    val row = JSONObject().put("category", choice.category).put("board", choice.board)
                        .put("panel", choice.panelFilter).put("page", pageIndex + 1).put("offset", cursor?.offset ?: 0)
                    report.put(row)
                    try {
                        val page = NewApiClient.rankingPage(choice, cursor)
                        row.put("count", page.items.size).put("selected", page.selectedFilter)
                            .put("nextOffset", page.next?.offset)
                            .put("groups", JSONArray(page.filterGroups.map { group ->
                                JSONObject().put("name", group.name).put("options", JSONArray(group.options.map {
                                    JSONObject().put("id", it.id).put("name", it.name)
                                }))
                            }))
                        assertEquals("服务端未确认筛选", choice.panelFilter, page.selectedFilter)
                        assertTrue("筛选目录缺失", page.filterGroups.isNotEmpty())
                        assertTrue("筛选结果为空", page.items.isNotEmpty())
                        assertTrue("续页重复上一页内容", page.items.none { it.id in firstIds })
                        firstIds += page.items.map { it.id }
                        if (pageIndex == 0) seenResults[choice] = page.items.map { it.id }
                        if (pageIndex == 0 && choice == RankingSelection(panelFilter = "cate_37")) assertNotNull(page.next)
                        page.next?.let { assertEquals(choice, it.selection); assertTrue(it.offset > (cursor?.offset ?: 0)) }
                        cursor = page.next
                        row.put("passed", true)
                    } catch (error: Throwable) {
                        row.put("passed", false).put("errorType", error.javaClass.simpleName)
                        throw error
                    } finally { output.writeText(report.toString(2)) }
                }
            }
            val total = seenResults.getValue(RankingSelection())
            assertTrue("筛选没有改变总榜结果", choices.filter { it.category == "all" && it.panelFilter.isNotEmpty() }
                .all { seenResults[it] != total })
        } finally {
            NewApiClient.configuredProfile = oldProfile
            NewApiClient.diagnosticLogger = oldLogger
        }
    }
}
