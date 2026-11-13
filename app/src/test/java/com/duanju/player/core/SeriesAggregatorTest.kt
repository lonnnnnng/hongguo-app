package com.duanju.player.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeriesAggregatorTest {

    @Test
    fun stripsSeasonSuffix() {
        assertEquals("谁说纨绔不能当状元", SeriesAggregator.baseTitle("谁说纨绔不能当状元第五季"))
        assertEquals("谁说纨绔不能当状元", SeriesAggregator.baseTitle("谁说纨绔不能当状元第十二季"))
        assertEquals("聚宝仙盆", SeriesAggregator.baseTitle("聚宝仙盆 第15季"))
        assertEquals("聚宝仙盆", SeriesAggregator.baseTitle("聚宝仙盆"))
    }

    @Test
    fun parsesSeasonNumbers() {
        assertEquals(1, SeriesAggregator.seasonNumber("聚宝仙盆"))
        assertEquals(2, SeriesAggregator.seasonNumber("聚宝仙盆第二季"))
        assertEquals(7, SeriesAggregator.seasonNumber("聚宝仙盆第七季"))
        assertEquals(10, SeriesAggregator.seasonNumber("聚宝仙盆第十季"))
        assertEquals(13, SeriesAggregator.seasonNumber("聚宝仙盆第十三季"))
        assertEquals(21, SeriesAggregator.seasonNumber("聚宝仙盆第二十一季"))
        assertEquals(15, SeriesAggregator.seasonNumber("聚宝仙盆第15季"))
    }

    @Test
    fun onlyCurrentSeasonMeansNotASeries() {
        val single = listOf(season("1", 1))
        assertEquals(false, SeriesAggregator.hasOtherSeason(single, "1"))
        val multi = listOf(season("1", 1), season("2", 2))
        assertEquals(true, SeriesAggregator.hasOtherSeason(multi, "1"))
    }

    private fun season(id: String, index: Int? = null, order: Boolean = true, playable: Boolean = true) =
        SeriesAggregator.Season(id, "第${index ?: id}季", "剧", index ?: 1, 100, "", playable, null, order, null, index)

    @Test
    fun nextSeasonUsesSmallestGreaterIndexWhenCurrentSeasonIsMissingFromResponse() {
        val seasons = listOf(season("2", 2), season("3", 3), season("4", 4))
        // 当前季完全不在接口结果里时无法判断季号，宁可停在末尾也不乱跳。
        assertNull(SeriesAggregator.nextSeason(seasons, "1"))
        val withCurrent = listOf(season("1", 1, order = false)) + seasons
        assertEquals("2", SeriesAggregator.nextSeason(withCurrent, "1")?.id)
        assertEquals("3", SeriesAggregator.nextSeason(withCurrent, "2")?.id)
        assertNull(SeriesAggregator.nextSeason(withCurrent, "4"))
    }

    @Test
    fun nextSeasonFallsBackToServerOrderWithoutSeasonIndexes() {
        val seasons = listOf(season("a", null), season("b", null), season("c", null))
            .map { it.copy(season = 1) }
        assertEquals("b", SeriesAggregator.nextSeason(seasons, "a")?.id)
        assertEquals("c", SeriesAggregator.nextSeason(seasons, "b")?.id)
        assertNull(SeriesAggregator.nextSeason(seasons, "c"))
    }
}
