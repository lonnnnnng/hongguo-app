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

    @Test fun oldDatabaseUpgradesWithoutLosingPausedTasksAndRetryBudgetPersists() {
        val file=app.getDatabasePath("cache-manager.db")
        file.parentFile!!.mkdirs()
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null).use { db ->
            db.execSQL("CREATE TABLE series (id TEXT PRIMARY KEY,title TEXT NOT NULL,cover TEXT NOT NULL DEFAULT '',count INTEGER NOT NULL DEFAULT 0,catalog TEXT NOT NULL DEFAULT 'ready',error TEXT NOT NULL DEFAULT '',created INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE episode (series TEXT NOT NULL,number INTEGER NOT NULL,video TEXT NOT NULL DEFAULT '',state TEXT NOT NULL,manual INTEGER NOT NULL DEFAULT 0,bytes INTEGER NOT NULL DEFAULT 0,total INTEGER NOT NULL DEFAULT 0,size INTEGER NOT NULL DEFAULT 0,quality INTEGER NOT NULL DEFAULT 0,speed INTEGER NOT NULL DEFAULT 0,error TEXT NOT NULL DEFAULT '',PRIMARY KEY(series,number))")
            db.execSQL("INSERT INTO series(id,title,count,created) VALUES('upgrade','升级测试',1,1)")
            db.execSQL("INSERT INTO episode(series,number,video,state,manual,bytes,total) VALUES('upgrade',1,'video','PAUSED',1,123,999)")
            db.version=1
        }
        val store=CacheStore.get(app)
        val old=store.episodes("upgrade").single()
        assertEquals(CacheState.PAUSED,old.state);assertEquals(123L,old.bytes);assertEquals(999L,old.total);assertEquals("video",old.video)
        assertEquals(0,old.retryCount);assertEquals(0L,old.retryAt)
        store.resume("upgrade");store.state("upgrade",1,CacheState.PREPARING)
        store.fail("upgrade",1,3,1000,2000)
        store.close();store.recover()
        val waiting=store.episodes("upgrade").single()
        assertEquals(CacheState.QUEUED,waiting.state);assertEquals(1,waiting.retryCount);assertEquals(3000L,waiting.retryAt)
        store.pause("upgrade");store.resume("upgrade")
        assertEquals(1,store.episodes("upgrade").single().retryCount)
        store.state("upgrade",1,CacheState.PREPARING);store.fail("upgrade",1,1,4000,2000)
        assertEquals(CacheState.FAILED,store.episodes("upgrade").single().state)
        store.resume("upgrade",failedOnly=true)
        assertEquals(0,store.episodes("upgrade").single().retryCount)
        assertEquals(CacheState.QUEUED,store.episodes("upgrade").single().state)
    }

    @Test fun lastCachedTimeUsesNewestCompletedFileAndDoesNotChangeOnScanOrRetry() {
        val store=CacheStore.get(app)
        val older=1_790_000_000_000L;val newer=older+60_000
        store.file("time",2).writeText("older complete")
        assertTrue(store.file("time",2).setLastModified(older))
        store.file("time",1).writeText("newest complete")
        assertTrue(store.file("time",1).setLastModified(newer))
        val imported=store.scan().series.single()
        assertEquals(newer,imported.lastCachedAt)
        store.accept(detail("time"));store.scan()
        store.state("time",3,CacheState.PREPARING)
        store.fail("time",3,3,System.currentTimeMillis(),2000)
        assertEquals(newer,store.scan().series.single().lastCachedAt)
        store.close();store.recover()
        assertEquals(newer,store.scan().series.single().lastCachedAt)
        store.file("time",3).writeText("new complete")
        assertTrue(store.file("time",3).setLastModified(newer+60_000))
        assertEquals(newer+60_000,store.scan().series.single().lastCachedAt)
    }
}
