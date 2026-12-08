package com.duanju.player.playback

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.duanju.player.AppSettings
import com.duanju.player.CacheActivity
import com.duanju.player.R
import com.duanju.player.cache.*
import com.duanju.player.core.*
import com.duanju.player.core.nativeapi.NewApiClient
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** long: 单调度线程串行变更任务；下载完成/取消真正退出后才释放名额，避免暂停后继续突破并发上限。 */
class EpisodeCacheService : Service() {
    private data class Active(val episode: CacheEpisode?, val task: TaskCancellation)
    private val workers=Executors.newFixedThreadPool(16)
    private val active=LinkedHashMap<String,Active>()
    private val main=Handler(Looper.getMainLooper())
    private lateinit var store:CacheStore
    @Volatile private var destroyed=false
    private var wakeLock:PowerManager.WakeLock?=null
    private var foregroundStarted=false
    private var lastNotice=0L
    @Volatile private var commandGeneration=0L
    private var handledGeneration=0L
    private var handledStartId=0
    private var retryWake:ScheduledFuture<*>?=null
    internal var retryDelayMillis:(Int)->Long = { retry -> minOf(2_000L shl (retry-1).coerceIn(0,4),30_000L) }
    internal var loadDetail:(String,TaskCancellation)->DirectClient.SeriesDetail={ id,task -> NewApiClient.detail(id,task) }
    internal var download:(String,List<DirectClient.SeriesEpisode>,Int,TaskCancellation)->Unit = { id,episodes,number,task ->
        EpisodeCacheDownloader.download(applicationContext,id,episodes,number,task) { progress ->
            post { if(active["${id}_$number"]?.task===task && !task.isCancelled) {
                store.progress(id,number,progress)
                publish()
            } }
        }
    }
    private val renew=object:Runnable {
        override fun run() {
            wakeLock?.acquire(TimeUnit.MINUTES.toMillis(30))
            if(wakeLock!=null) main.postDelayed(this,TimeUnit.MINUTES.toMillis(10))
        }
    }
    override fun onCreate() {
        super.onCreate()
        running=true
        store=CacheStore.get(this)
        if(Build.VERSION.SDK_INT>=26) getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL,"剧集缓存",NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        controller.execute { store.recover(); store.scan() }
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        val generation=++commandGeneration
        if(!foregroundStarted) {
            ServiceCompat.startForeground(this,NOTICE,notification(emptyList()),if(Build.VERSION.SDK_INT>=29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
            foregroundStarted=true
        }
        post {
            handledGeneration=generation
            handledStartId=startId
            val id=intent?.getStringExtra("dramaId")?.takeIf(CacheStore::validId)
            val numbers=intent?.getIntArrayExtra("numbers")?.toSet()
            when(intent?.action) {
                PAUSE, STOP -> { store.pause(id,numbers); cancelMatching(id,numbers) }
                RESUME -> store.resume(id,numbers)
                RETRY -> store.resume(id,numbers,true)
                RETRY_LIMIT -> Unit
                DELETE -> if(id!=null) {
                    // long: 播放中的文件不删除；主动下载由本服务先取消并等其退出后清理。
                    val selected=store.selected(id,numbers)
                    val blocked=selected.any { VideoCache.isProtected(store.file(id,it.number)) && it.key !in active }
                    if(blocked) showMessage("有分集正在播放或自动缓存，请结束播放后删除")
                    else { store.markDelete(id,numbers); cancelMatching(id,numbers) }
                }
                LIMIT -> {
                    val limit=AppSettings.downloadThreads(this)
                    active.values.filter { it.episode!=null && !it.task.isCancelled }.drop(limit).forEach {
                        val ep=it.episode!!; store.state(ep.series,ep.number,CacheState.QUEUED); it.task.cancel()
                    }
                }
                else -> if(id!=null) store.enqueue(id,intent?.getStringExtra("title").orEmpty())
            }
            schedule()
        }
        return START_STICKY
    }
    private fun cancelMatching(id:String?,numbers:Set<Int>?) {
        active.forEach { (key,value) ->
            val matches=if(value.episode!=null) (id==null || value.episode.series==id) && (numbers==null || value.episode.number in numbers)
                else numbers==null && (id==null || key=="catalog:$id")
            if(matches) value.task.cancel()
        }
    }
    private fun schedule() {
        if(destroyed) return
        retryWake?.cancel(false); retryWake=null
        finishDeletes()
        // long: 降低重试次数或关闭后，撤下尚未启动且超出新上限的补试，不中断已在下载的分集。
        val retryLimit=AppSettings.cacheRetryCount(this)
        store.episodes().filter { it.state==CacheState.QUEUED && it.retryAt>0 && it.retryCount>retryLimit }.forEach {
            store.state(it.series,it.number,CacheState.FAILED,"自动重试已停止，可手动重试")
        }
        val series=store.series()
        val loading=series.firstOrNull { it.catalog=="queued" && "catalog:${it.id}" !in active }
        if(loading!=null && active.keys.none { it.startsWith("catalog:") }) {
            val key="catalog:${loading.id}"; val task=TaskCancellation()
            active[key]=Active(null,task); store.catalog(loading.id,"loading")
            workers.execute {
                val result=runCatching { task.check(); loadDetail(loading.id,task).also { check(it.id==loading.id); task.check() } }
                post {
                    if(active[key]?.task!==task) return@post
                    active.remove(key)
                    if(!task.isCancelled) result.onSuccess { store.accept(it); store.scan() }
                        .onFailure { store.catalog(loading.id,"failed","读取目录失败，请重试") }
                    schedule()
                }
            }
        }
        val limit=AppSettings.downloadThreads(this)
        val now=System.currentTimeMillis()
        val pending=store.episodes().filter { it.state==CacheState.QUEUED && it.retryAt<=now && it.key !in active }
        for(ep in pending) {
            if(active.values.count { it.episode!=null }>=limit) break
            val task=TaskCancellation(); active[ep.key]=Active(ep,task)
            store.state(ep.series,ep.number,CacheState.PREPARING)
            workers.execute {
                val result=runCatching {
                    task.check()
                    val chapters=store.episodes(ep.series).map { DirectClient.SeriesEpisode(it.number,it.video,0,false) }
                    download(ep.series,chapters,ep.number,task)
                    task.check(); check(VideoCache.isComplete(store.file(ep.series,ep.number))) { "缓存成品未生成" }
                }
                post {
                    if(active[ep.key]?.task!==task) return@post
                    active.remove(ep.key)
                    if(!task.isCancelled) {
                        result.onSuccess { store.state(ep.series,ep.number,CacheState.DONE); store.scan() }
                            .onFailure { error ->
                                if(error is CacheSpaceException || (error.message.orEmpty().contains("ENOSPC"))) {
                                    store.pause(); cancelMatching(null,null)
                                    store.state(ep.series,ep.number,CacheState.PAUSED,"空间不足，请清理后继续")
                                    showMessage("存储空间不足，缓存任务已暂停")
                                } else store.fail(ep.series,ep.number,AppSettings.cacheRetryCount(this),System.currentTimeMillis(),retryDelayMillis(ep.retryCount+1))
                            }
                    }
                    schedule()
                }
            }
        }
        // long: 等待补试只预约调度器，不占用下载线程；暂停/删除会取消预约，继续受全局并发上限控制。
        val nextRetry=store.episodes().filter { it.state==CacheState.QUEUED && it.retryAt>now }
            .minOfOrNull { it.retryAt }
        if(nextRetry!=null) retryWake=controller.schedule({ if(!destroyed) schedule() },
            (nextRetry-System.currentTimeMillis()).coerceAtLeast(1),TimeUnit.MILLISECONDS)
        val unfinished=store.series().any { it.active }
        val busy=active.isNotEmpty() || unfinished
        main.post {
            if(destroyed) return@post
            if(busy && wakeLock==null) {
                wakeLock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"hongguo:episode-cache").apply { setReferenceCounted(false) }
                renew.run()
            }
        }
        publish(force=true)
        val generation=handledGeneration
        val startId=handledStartId
        if(!busy) main.post {
            // long: 新指令到达后不撤销前台服务，避免旧的空闲回调中止刚恢复的任务。
            if (generation!=commandGeneration || destroyed) return@post
            releasePower()
            stopForeground(STOP_FOREGROUND_DETACH)
            foregroundStarted=false
            stopSelfResult(startId)
        }
    }
    private fun finishDeletes() = synchronized(store) {
        store.episodes().filter { it.state==CacheState.DELETING && it.key !in active && "catalog:${it.series}" !in active }.forEach { ep ->
            val file=store.file(ep.series,ep.number)
            val partial=EpisodeCacheDownloader.partial(this,ep.series,ep.number)
            if(VideoCache.deleteManaged(file) && VideoCache.deleteManaged(partial)) {
                VideoCache.dir(this).listFiles().orEmpty().filter { it.name.startsWith(file.name+".") && it.name.endsWith(".tmp") }.forEach { VideoCache.deleteManaged(it) }
                CacheMeta.remove(this,file); store.remove(ep.series,ep.number)
            } else { store.state(ep.series,ep.number,if(VideoCache.isComplete(file)) CacheState.DONE else CacheState.PAUSED,"文件正在使用，请稍后删除"); showMessage("部分缓存正在使用，已保留") }
        }
        store.series().filter { it.catalog=="deleting" && "catalog:${it.id}" !in active && it.episodes.any { e -> e.state!=CacheState.DELETING } }.forEach { store.catalog(it.id,"ready") }
        store.prune()
    }
    @android.annotation.SuppressLint("MissingPermission")
    private fun publish(force:Boolean=false) {
        val series=store.series().filter { it.episodes.isNotEmpty() || it.catalog!="ready" }
        main.post {
            if(destroyed) return@post
            summaries.clear()
            series.forEach { item ->
                val phase=when { item.active -> CacheProgress.Phase.RUNNING; item.label=="已暂停" -> CacheProgress.Phase.PAUSED;
                    item.label=="部分失败" -> CacheProgress.Phase.FAILED; else -> CacheProgress.Phase.DONE }
                val state=CacheProgress(item.id,item.title,item.complete,maxOf(item.count,item.episodes.size),item.episodes.count { it.state==CacheState.FAILED },phase)
                summaries[item.id]=state; observers.toList().forEach { it(state) }
            }
            val now=SystemClock.elapsedRealtime()
            if(series.isEmpty()) { getSystemService(NotificationManager::class.java).cancel(NOTICE); return@post }
            if(force || now-lastNotice>=1000) { lastNotice=now; getSystemService(NotificationManager::class.java).notify(NOTICE,notification(series)) }
        }
    }
    private fun notification(series:List<CacheSeries>):Notification {
        val active=series.any { it.active }; val paused=series.any { it.label=="已暂停" }
        val fraction=if(series.sumOf {it.episodes.size}==0) 0 else (series.sumOf {s->s.episodes.sumOf {it.fraction}}/series.sumOf {it.episodes.size}*1000).toInt()
        val count=series.sumOf { it.complete }; val total=series.sumOf { it.episodes.size }
        val open=PendingIntent.getActivity(this,0,Intent(this,CacheActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val command=Intent(this,EpisodeCacheService::class.java).setAction(if(active) PAUSE else RESUME)
        val action=if(Build.VERSION.SDK_INT>=26) PendingIntent.getForegroundService(this,1,command,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            else PendingIntent.getService(this,1,command,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_cache_download)
            .setContentTitle(when {active->"正在缓存剧集";paused->"缓存已暂停";series.any { it.hasTask }->"缓存任务待处理";else->"缓存已完成"})
            .setContentText("已缓存 $count/$total 集" + when {
                series.any { it.label=="等待自动重试" } && series.none { s->s.episodes.any {it.running} } -> " · 等待自动重试"
                active -> " · ${VideoCache.formatSize(series.sumOf { it.speed })}/s"
                else -> " · 点击管理"
            })
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(active).setAutoCancel(!active)
            .setProgress(if(active) 1000 else 0,if(active) fraction else 0,active && total==0)
            .apply { if(active || paused) addAction(R.drawable.ic_cache_download,if(active) "全部暂停" else "全部继续",action) }.build()
    }
    private fun post(block:()->Unit) { if(!destroyed) runCatching { controller.execute { if(!destroyed) block() } } }
    private fun showMessage(text:String)=main.post { android.widget.Toast.makeText(this,text,android.widget.Toast.LENGTH_LONG).show() }
    private fun releasePower() { main.removeCallbacks(renew); wakeLock?.let { if(it.isHeld) it.release() }; wakeLock=null }
    override fun onTimeout(startId:Int,fgsType:Int) { post { store.pause(); cancelMatching(null,null); schedule() } }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onDestroy() {
        destroyed=true
        running=false
        // long: 不把系统回收误记为用户暂停；重新创建服务时恢复原有进行中状态。
        controller.execute { retryWake?.cancel(false); retryWake=null; active.values.forEach { it.task.cancel() }; workers.shutdown(); active.clear() }
        main.removeCallbacksAndMessages(null); releasePower(); super.onDestroy()
    }
    companion object {
        // long: 服务重建仍串行排在旧服务取消之后，避免旧调度器覆盖恢复后的任务状态。
        private val controller=Executors.newSingleThreadScheduledExecutor { Thread(it,"cache-coordinator").apply { isDaemon=true } }
        @Volatile internal var running=false
            private set
        private const val CHANNEL="episode-cache"
        private const val NOTICE=1201
        private const val STOP="com.duanju.player.STOP_EPISODE_CACHE"
        internal const val PAUSE="cache.pause"
        internal const val RESUME="cache.resume"
        internal const val RETRY="cache.retry"
        internal const val DELETE="cache.delete"
        internal const val LIMIT="cache.limit"
        internal const val RETRY_LIMIT="cache.retry_limit"
        private val summaries=LinkedHashMap<String,CacheProgress>()
        private val observers=LinkedHashSet<(CacheProgress)->Unit>()
        internal fun state(id:String)=summaries[id]
        internal fun observe(observer:(CacheProgress)->Unit):Closeable { observers.add(observer); return Closeable { observers.remove(observer) } }
        fun start(context:Context,id:String,title:String)=command(context,null,id,title=title)
        fun stop(context:Context)=command(context,PAUSE)
        internal fun command(context:Context,action:String?,id:String?=null,numbers:Set<Int>?=null,title:String="") {
            ContextCompat.startForegroundService(context,Intent(context,EpisodeCacheService::class.java).setAction(action)
                .putExtra("dramaId",id?.substringAfter(':')).putExtra("title",title).apply { if(numbers!=null) putExtra("numbers",numbers.toIntArray()) })
        }
    }
}
