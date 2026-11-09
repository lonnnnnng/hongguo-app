package com.duanju.player.core

import org.junit.Assert.assertEquals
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

}
