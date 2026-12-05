package com.duanju.player.cache

import com.duanju.player.HistoryEntry
import com.duanju.player.HistoryStore
import com.duanju.player.core.DirectClient
import com.duanju.player.core.VideoCache
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class CacheStoreTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private fun detail(id:String)=DirectClient.SeriesDetail(id,"缓存测试","cover",3,0,1,"",emptyList(),"",(1..3).map {DirectClient.SeriesEpisode(it,"v$it",60,false)})
    @Test fun oldFilesImportWithHistoryAndPausedStateSurvivesServiceRecovery() {
        val store=CacheStore.get(app)
        HistoryStore.upsert(app,HistoryEntry("77","旧剧",3,2,0,1,"cover"))
        store.file("77",1).writeText("old cache")
        val old=store.scan().series.single()
        assertEquals("旧剧",old.title);assertEquals(1,old.complete);assertFalse(old.episodes.single().manual)
        store.enqueue("77","旧剧");store.accept(detail("77"));store.scan()
        store.pause("77");store.recover()
        assertEquals(listOf(CacheState.DONE,CacheState.PAUSED,CacheState.PAUSED),store.episodes("77").map {it.state})
        store.resume("77",setOf(2))
        assertEquals(listOf(CacheState.DONE,CacheState.QUEUED,CacheState.PAUSED),store.episodes("77").map {it.state})
    }
    @Test fun legacyQueueMigratesEvenWhenItsFinishedEpisodesWereAlreadyScanned() {
        val store=CacheStore.get(app)
        store.file("legacy",1).writeText("completed")
        store.scan()
        app.getSharedPreferences("episode-cache-queue",0).edit().putString("queue", """[{"id":"legacy","title":"旧版队列"}]""").commit()
        store.recover()
        assertEquals("queued",store.series().single().catalog)
        assertEquals("旧版队列",store.series().single().title)
        assertEquals(CacheState.DONE,store.episodes("legacy").single().state)
        store.catalog("legacy","paused")
        store.recover()
        assertEquals("paused",store.series().single().catalog)
    }
    @Test fun deletingRecordCannotBeResurrectedByConcurrentScanAndExternalClearRemainsVisible() {
        val store=CacheStore.get(app);store.enqueue("99","剧");store.accept(detail("99"))
        val file=store.file("99",1);file.writeText("complete");store.scan();store.markDelete("99",setOf(1));store.scan()
        assertEquals(CacheState.DELETING,store.episodes("99").first().state)
        store.state("99",1,CacheState.DONE);file.delete();store.scan()
        assertEquals(CacheState.PAUSED,store.episodes("99").first().state)
        assertEquals("缓存文件已被清理",store.episodes("99").first().error)
    }
}
