package com.duanju.player.playback

import com.duanju.player.core.DirectClient
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SeriesCatalogTest {
    private fun detail() = DirectClient.SeriesDetail("1", "剧", null, 30, 0, 0, "", emptyList(), "",
        (1..30).map { DirectClient.SeriesEpisode(it, "$it", 10, false) })
    @Test fun refreshIsNonBlockingAndOnlineEpisodesShareItsResult() {
        val started = CountDownLatch(1); val release = CountDownLatch(1); val count = AtomicInteger()
        val catalog = SeriesCatalog({ count.incrementAndGet(); started.countDown(); release.await(); detail() }, {})
        try {
            val future = catalog.refresh()
            assertTrue(started.await(2, TimeUnit.SECONDS)); assertFalse(future.isDone)
            assertSame(future, catalog.refresh())
            release.countDown()
            assertEquals(30, catalog.get().episodes); assertEquals(30, catalog.get().episodes)
            assertEquals(1, count.get())
        } finally { release.countDown(); catalog.close() }
    }
    @Test fun failureCanBeRetriedWithoutChangingOfflinePlayback() {
        val count = AtomicInteger()
        SeriesCatalog({ if (count.incrementAndGet() == 1) throw IOException("offline") else detail() }, {}).use {
            assertThrows(IOException::class.java) { it.get() }
            assertEquals(30, it.get().episodes); assertEquals(2, count.get())
        }
    }
}
