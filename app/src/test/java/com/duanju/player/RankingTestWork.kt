package com.duanju.player

import android.os.Looper
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

internal fun awaitRanking(condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (System.nanoTime() < deadline) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        Thread.sleep(5)
    }
    assertTrue("榜单请求未在截止前完成", condition())
}
internal fun finishRanking(fragment: RankingFragment) = awaitRanking { fragment.requestsIdle }
