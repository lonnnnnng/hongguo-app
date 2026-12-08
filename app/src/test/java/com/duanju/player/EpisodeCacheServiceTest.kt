package com.duanju.player

import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import com.duanju.player.cache.CacheSpaceException
import com.duanju.player.cache.CacheState
import com.duanju.player.cache.CacheStore
import com.duanju.player.core.DirectClient
import com.duanju.player.core.VideoCache
import com.duanju.player.playback.CacheProgress
import com.duanju.player.playback.EpisodeCacheService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
@LooperMode(LooperMode.Mode.PAUSED)
class EpisodeCacheServiceTest {
    private fun detail(id: String, count: Int) = DirectClient.SeriesDetail(id, "缓存测试", null, count, 0, 1, "", emptyList(), "",
        (1..count).map { DirectClient.SeriesEpisode(it, "v$it", 60, false) })
    private fun start(service: EpisodeCacheService, id: String) = service.onStartCommand(
        Intent(service, EpisodeCacheService::class.java).putExtra("dramaId", id).putExtra("title", "缓存测试"), 0, 1)
    private fun await(check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6)
        while (!check() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(check())
    }

    @Test fun eightWorkersSkipCompletedDeduplicateQueueAndReleaseForegroundResources() {
        val host = Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service = host.get()
        val id = "service-eight"
        val gate = CountDownLatch(1)
        val started = CountDownLatch(8)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val calls = AtomicInteger()
        val directory = VideoCache.dir(service)
        File(directory, "${id}_1.mp4").writeText("already cached")
        service.loadDetail = { _, _ -> detail(id, 10) }
        service.download = { series, _, episode, task ->
            calls.incrementAndGet()
            val concurrent = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, concurrent) }
            started.countDown()
            try {
                check(gate.await(5, TimeUnit.SECONDS))
                task.check()
                File(directory, "${series}_$episode.mp4").writeText("complete")
            } finally { active.decrementAndGet() }
        }
        try {
            start(service, id)
            await { started.count==0L }
            val lock = ShadowPowerManager.getLatestWakeLock()
            assertTrue(lock.isHeld)
            assertTrue(shadowOf(service).isForegroundStopped.not())
            start(service, id)
            assertEquals(8, calls.get())
            // long: 没有 Activity、保持灭屏也继续执行；完成后必须释放唤醒锁与前台通知。
            shadowOf(service.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(false)
            gate.countDown()
            await { EpisodeCacheService.state(id)?.phase == CacheProgress.Phase.DONE && shadowOf(service).isStoppedBySelf }
            assertEquals(8, peak.get())
            assertEquals(9, calls.get())
            assertEquals(10, EpisodeCacheService.state(id)?.cached)
            assertFalse(lock.isHeld)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertNull(service.getSharedPreferences("episode-cache-queue", 0).getString("queue", null))
        } finally { gate.countDown(); host.destroy(); directory.listFiles()?.filter { it.name.startsWith(id) }?.forEach { it.delete() } }
    }

    @Test fun pauseNotificationCancelsInFlightAndKeepsSavedQueue() {
        val host = Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service = host.get()
        val id = "service-stop"
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val gate = CountDownLatch(1)
        service.loadDetail = { _, _ -> detail(id, 1) }
        service.download = { _, _, _, task ->
            task.onCancel { cancelled.countDown(); gate.countDown() }.use {
                started.countDown(); gate.await(5, TimeUnit.SECONDS); task.check()
            }
        }
        try {
            start(service, id)
            await { started.count==0L }
            val lock = ShadowPowerManager.getLatestWakeLock()
            val notification = shadowOf(service.getSystemService(NotificationManager::class.java)).getNotification(1201)
            val stopIntent = shadowOf(notification.actions.single().actionIntent).savedIntent
            service.onStartCommand(stopIntent, 0, 2)
            await { cancelled.count==0L && EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.PAUSED && !lock.isHeld }
            assertEquals(com.duanju.player.cache.CacheState.PAUSED,com.duanju.player.cache.CacheStore.get(service).episodes(id).single().state)
            assertNull(service.getSharedPreferences("episode-cache-queue", 0).getString("queue", null))
        } finally { gate.countDown(); host.destroy() }
    }

    @Test fun failedEpisodesAreNotCountedAsCachedAndRetryOnlyDownloadsMissingFiles() {
        val host = Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service = host.get()
        val id = "service-retry"
        AppSettings.setCacheRetryCount(service,0)
        val directory = VideoCache.dir(service)
        val calls = java.util.concurrent.CopyOnWriteArrayList<Int>()
        service.loadDetail = { _, _ -> detail(id, 2) }
        service.download = { _, _, episode, _ ->
            if (episode == 2) throw java.io.IOException("fixture network failure")
            File(directory, "${id}_$episode.mp4").writeText("complete")
        }
        try {
            start(service, id)
            await { EpisodeCacheService.state(id)?.phase == CacheProgress.Phase.FAILED }
            assertEquals(1, EpisodeCacheService.state(id)?.cached)
            assertEquals(1, EpisodeCacheService.state(id)?.failed)
            service.download = { _, _, episode, _ -> calls.add(episode); File(directory, "${id}_$episode.mp4").writeText("complete") }
            start(service, id)
            await { EpisodeCacheService.state(id)?.phase == CacheProgress.Phase.DONE && shadowOf(service).isStoppedBySelf }
            assertEquals(listOf(2), calls)
        } finally { host.destroy(); directory.listFiles()?.filter { it.name.startsWith(id) }?.forEach { it.delete() } }
    }

    @Test fun interruptedServiceRestoresQueueAndOnlyRetriesMissingEpisodes() {
        val id = "service-restore"
        val first = Robolectric.buildService(EpisodeCacheService::class.java).create()
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        first.get().loadDetail = { _, _ -> detail(id, 2) }
        first.get().download = { _, _, _, task ->
            task.onCancel { gate.countDown() }.use { started.countDown(); gate.await(5, TimeUnit.SECONDS); task.check() }
        }
        start(first.get(), id)
        await { started.count==0L }
        first.destroy()
        val directory = VideoCache.dir(first.get())
        File(directory, "${id}_1.mp4").writeText("already finished")
        val second = Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service = second.get()
        val calls = java.util.concurrent.CopyOnWriteArrayList<Int>()
        service.loadDetail = { _, _ -> detail(id, 2) }
        service.download = { _, _, episode, _ -> calls.add(episode); File(directory, "${id}_$episode.mp4").writeText("complete") }
        try {
            service.onStartCommand(null, 0, 2)
            await { EpisodeCacheService.state(id)?.phase == CacheProgress.Phase.DONE && shadowOf(service).isStoppedBySelf }
            assertEquals(listOf(2), calls)
            assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        } finally { second.destroy(); directory.listFiles()?.filter { it.name.startsWith(id) }?.forEach { it.delete() } }
    }
    @Test fun changingLimitWaitsForCancelledWorkersBeforeRefillingAndPausePersists() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=com.duanju.player.cache.CacheStore.get(service)
        val id="limit";val active=AtomicInteger();val exited=AtomicInteger()
        AppSettings.setDownloadThreads(service,4)
        service.loadDetail={_,_->detail(id,6)}
        service.download={_,_,_,task->
            active.incrementAndGet()
            try { while(!task.isCancelled) Thread.sleep(5); task.check() }
            finally { active.decrementAndGet();exited.incrementAndGet() }
        }
        fun command(action:String)=service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(action),0,2)
        try {
            start(service,id);await {active.get()==4}
            AppSettings.setDownloadThreads(service,1);command(EpisodeCacheService.LIMIT)
            await {active.get()==1 && exited.get()==3}
            assertEquals(5,store.episodes(id).count {it.state==com.duanju.player.cache.CacheState.QUEUED})
            AppSettings.setDownloadThreads(service,2);command(EpisodeCacheService.LIMIT)
            await {active.get()==2}
            command(EpisodeCacheService.PAUSE)
            await {active.get()==0 && EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.PAUSED}
            store.recover()
            assertTrue(store.episodes(id).all {it.state==com.duanju.player.cache.CacheState.PAUSED})
            command(EpisodeCacheService.RESUME);await {active.get()==2}
        } finally {host.destroy();await {active.get()==0}}
    }

    @Test fun deletingWaitsForActualWorkerExitAndPreservesPlayingFile() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=com.duanju.player.cache.CacheStore.get(service)
        val id="delete";val started=CountDownLatch(1);val cancelled=CountDownLatch(1);val release=CountDownLatch(1)
        val partial=com.duanju.player.playback.EpisodeCacheDownloader.partial(service,id,1)
        service.loadDetail={_,_->detail(id,1)}
        service.download={_,_,_,task->
            VideoCache.protect(partial).use {
                partial.mkdirs();File(partial,"source.part").writeText("saved segment")
                task.onCancel {cancelled.countDown()}.use {started.countDown();release.await(5,TimeUnit.SECONDS);task.check()}
            }
        }
        fun delete()=service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(EpisodeCacheService.DELETE).putExtra("dramaId",id),0,2)
        try {
            start(service,id);await {started.count==0L}
            delete();await {cancelled.count==0L}
            assertTrue(partial.exists())
            release.countDown();await {store.episodes(id).isEmpty()}
            assertFalse(partial.exists())
            val file=store.file(id,1);file.writeText("playing complete");store.scan()
            VideoCache.protect(file).use {
                delete()
                await {org.robolectric.shadows.ShadowToast.getTextOfLatestToast()?.contains("结束播放")==true}
                assertTrue(file.exists());assertEquals(1,store.episodes(id).size)
            }
            delete();await {store.episodes(id).isEmpty() && !file.exists()}
        } finally {release.countDown();host.destroy()}
    }

    @Test fun defaultRetriesOnlyFailedEpisodesAndSuccessDoesNotRedownloadCompletedFiles() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=CacheStore.get(service);val id="auto-success"
        val attempts=java.util.concurrent.ConcurrentHashMap<Int,AtomicInteger>()
        store.file(id,1).writeText("already cached")
        service.retryDelayMillis={20}
        service.loadDetail={_,_->detail(id,4)}
        service.download={_,_,episode,_->
            val count=attempts.computeIfAbsent(episode) { AtomicInteger() }.incrementAndGet()
            if(episode==2 && count<=3 || episode==3 && count==1) throw java.io.IOException("temporary")
            store.file(id,episode).writeText("complete")
        }
        try {
            assertEquals(3,AppSettings.cacheRetryCount(service))
            start(service,id)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.DONE && shadowOf(service).isStoppedBySelf}
            assertNull(attempts[1]);assertEquals(4,attempts[2]!!.get());assertEquals(2,attempts[3]!!.get());assertEquals(1,attempts[4]!!.get())
            assertTrue(store.episodes(id).all {it.retryCount==0 && it.retryAt==0L})
            assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
        } finally {host.destroy()}
    }

    @Test fun retryBudgetStopsAtThreeAndManualRetryStartsNewBudget() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=CacheStore.get(service);val id="auto-exhausted"
        val attempts=AtomicInteger()
        service.retryDelayMillis={20}
        service.loadDetail={_,_->detail(id,1)}
        service.download={_,_,_,_-> attempts.incrementAndGet();throw java.io.IOException("permanent fixture failure")}
        try {
            start(service,id)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.FAILED && shadowOf(service).isStoppedBySelf}
            assertEquals(4,attempts.get());assertEquals(3,store.episodes(id).single().retryCount)
            assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
            service.download={_,_,episode,_->
                if(attempts.incrementAndGet()==5) throw java.io.IOException("temporary")
                store.file(id,episode).writeText("complete")
            }
            service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(EpisodeCacheService.RETRY).putExtra("dramaId",id),0,2)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.DONE}
            assertEquals(6,attempts.get())
        } finally {host.destroy()}
    }

    @Test fun retryWaitReleasesWorkerSlotAndHonorsConfiguredConcurrency() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=CacheStore.get(service);val id="auto-queue"
        val order=java.util.concurrent.CopyOnWriteArrayList<Int>();val started=CountDownLatch(1);val gate=CountDownLatch(1)
        AppSettings.setDownloadThreads(service,1)
        service.retryDelayMillis={50}
        service.loadDetail={_,_->detail(id,2)}
        service.download={_,_,episode,task->
            order.add(episode)
            if(episode==1 && order.size==1) throw java.io.IOException("temporary")
            if(episode==2) task.onCancel {gate.countDown()}.use {started.countDown();gate.await(5,TimeUnit.SECONDS);task.check()}
            store.file(id,episode).writeText("complete")
        }
        try {
            start(service,id);await {started.count==0L}
            Thread.sleep(150)
            assertEquals(listOf(1,2),order)
            gate.countDown();await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.DONE}
            assertEquals(listOf(1,2,1),order)
        } finally {gate.countDown();host.destroy()}
    }

    @Test fun pendingRetrySurvivesServiceRecreationWithoutResettingBudget() {
        val first=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val id="auto-recreate";val store=CacheStore.get(first.get());val attempts=AtomicInteger()
        first.get().retryDelayMillis={300}
        first.get().loadDetail={_,_->detail(id,1)}
        first.get().download={_,_,_,_->attempts.incrementAndGet();throw java.io.IOException("temporary")}
        start(first.get(),id)
        await {store.episodes(id).singleOrNull()?.retryAt?.let {it>0}==true}
        first.destroy()
        val second=Robolectric.buildService(EpisodeCacheService::class.java).create();val service=second.get()
        service.retryDelayMillis={20}
        service.loadDetail={_,_->throw AssertionError("existing catalog must be reused")}
        service.download={_,_,_,_->attempts.incrementAndGet();throw java.io.IOException("persistent")}
        try {
            service.onStartCommand(null,0,2)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.FAILED && shadowOf(service).isStoppedBySelf}
            assertEquals(4,attempts.get());assertEquals(3,store.episodes(id).single().retryCount)
        } finally {second.destroy()}
    }

    @Test fun pauseAndDeleteCancelPendingRetries() {
        for(action in listOf(EpisodeCacheService.PAUSE,EpisodeCacheService.DELETE)) {
            val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
            val service=host.get();val store=CacheStore.get(service);val id=if(action==EpisodeCacheService.PAUSE) "auto-pause" else "auto-delete"
            val calls=AtomicInteger()
            service.retryDelayMillis={300}
            service.loadDetail={_,_->detail(id,1)}
            service.download={_,_,_,_->calls.incrementAndGet();throw java.io.IOException("temporary")}
            try {
                start(service,id);await {store.episodes(id).singleOrNull()?.retryAt?.let {it>0}==true}
                service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(action).putExtra("dramaId",id),0,2)
                await {if(action==EpisodeCacheService.PAUSE) store.episodes(id).single().state==CacheState.PAUSED else store.episodes(id).isEmpty()}
                Thread.sleep(400);shadowOf(Looper.getMainLooper()).idle()
                assertEquals(1,calls.get())
                if(action==EpisodeCacheService.PAUSE) {
                    service.download={_,_,episode,_->calls.incrementAndGet();store.file(id,episode).writeText("complete")}
                    service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(EpisodeCacheService.RESUME).putExtra("dramaId",id),0,3)
                    await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.DONE}
                    assertEquals(2,calls.get())
                }
            } finally {host.destroy()}
        }
    }

    @Test fun disablingRetriesCancelsWaitingAttemptAndSpaceFailurePausesWithoutRetry() {
        val host=Robolectric.buildService(EpisodeCacheService::class.java).create()
        val service=host.get();val store=CacheStore.get(service);val id="auto-disable";val calls=AtomicInteger()
        service.retryDelayMillis={300}
        service.loadDetail={_,_->detail(id,1)}
        service.download={_,_,_,_->calls.incrementAndGet();throw java.io.IOException("temporary")}
        try {
            start(service,id);await {store.episodes(id).singleOrNull()?.retryAt?.let {it>0}==true}
            AppSettings.setCacheRetryCount(service,0)
            service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(EpisodeCacheService.RETRY_LIMIT),0,2)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.FAILED}
            Thread.sleep(400);assertEquals(1,calls.get())
            AppSettings.setCacheRetryCount(service,3)
            service.download={_,_,_,_->calls.incrementAndGet();throw CacheSpaceException()}
            service.onStartCommand(Intent(service,EpisodeCacheService::class.java).setAction(EpisodeCacheService.RETRY).putExtra("dramaId",id),0,3)
            await {EpisodeCacheService.state(id)?.phase==CacheProgress.Phase.PAUSED && shadowOf(service).isStoppedBySelf}
            assertEquals(2,calls.get());assertEquals(0,store.episodes(id).single().retryCount)
            assertEquals(0L,store.episodes(id).single().retryAt)
        } finally {host.destroy()}
    }

}
