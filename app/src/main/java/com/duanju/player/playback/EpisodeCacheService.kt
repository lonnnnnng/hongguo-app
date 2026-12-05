package com.duanju.player.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.duanju.player.DetailActivity
import com.duanju.player.R
import com.duanju.player.core.DirectClient
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.NewApiClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** long: 用户主动缓存由 dataSync 前台服务持有，页面退出、锁屏和主题重建都不再取消任务。 */
class EpisodeCacheService : Service() {
    private data class Request(val id: String, val title: String)
    private val queue = ArrayDeque<Request>()
    private val main = Handler(Looper.getMainLooper())
    private val coordinator = Executors.newSingleThreadExecutor()
    private val workers = Executors.newFixedThreadPool(8)
    private var current: Request? = null
    private var cancellation: TaskCancellation? = null
    private var job: Future<*>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false
    internal var loadDetail: (String, TaskCancellation) -> DirectClient.SeriesDetail = { id, task -> NewApiClient.detail(id, task) }
    internal var download: (String, List<DirectClient.SeriesEpisode>, Int, TaskCancellation) -> Unit =
        { id, episodes, episode, task -> EpisodeCacheDownloader.download(applicationContext, id, episodes, episode, task) }
    private val renewWakeLock = object : Runnable {
        override fun run() {
            // long: 每次持锁都有截止；服务存活且有任务才续期，异常结束不会永久持有 CPU。
            wakeLock?.acquire(TimeUnit.MINUTES.toMillis(30))
            main.postDelayed(this, TimeUnit.MINUTES.toMillis(10))
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "剧集缓存", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "显示后台缓存进度，可随时停止"
                    setShowBadge(false)
                })
        }
        val saved = runCatching { JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString("queue", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until saved.length()) {
            val item = saved.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank() && queue.none { it.id == id }) queue.add(Request(id, item.optString("title")))
        }
        queue.forEach { publish(CacheProgress(it.id, it.title)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            cancelAll()
            return START_NOT_STICKY
        }
        // long: 先满足前台启动时限，再读目录/下载；进程被回收时从持久队列恢复并跳过完整缓存。
        if (!foregroundStarted) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(null),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
            foregroundStarted = true
        }
        val id = intent?.getStringExtra("dramaId").orEmpty()
        if (id.isNotBlank() && current?.id != id && queue.none { it.id == id }) {
            val request = Request(id, intent?.getStringExtra("title").orEmpty())
            queue.add(request)
            publish(CacheProgress(request.id, request.title))
            persist()
        }
        if (current == null) startNext()
        return if (current != null || queue.isNotEmpty()) START_STICKY else START_NOT_STICKY
    }

    private fun startNext() {
        if (queue.isEmpty()) {
            releasePower()
            if (foregroundStarted) stopForeground(STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
            stopSelf()
            return
        }
        val request = queue.removeFirst().also { current = it }
        val task = TaskCancellation().also { cancellation = it }
        persist()
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hongguo:episode-cache").apply {
                setReferenceCounted(false)
            }
            renewWakeLock.run()
        }
        update(CacheProgress(request.id, request.title, phase = CacheProgress.Phase.LOADING))
        job = coordinator.submit {
            val result = try {
                task.check()
                val detail = loadDetail(request.id, task)
                task.check()
                check(detail.id == request.id) { "目录与缓存任务不匹配" }
                CacheBatch(applicationContext, workers, download).run(detail, task) { state ->
                    main.post { if (cancellation === task && !task.isCancelled) update(state) }
                }
            } catch (error: Exception) {
                if (!task.isCancelled) android.util.Log.w("EpisodeCache", "整季缓存失败", error)
                CacheProgress(request.id, request.title, phase = if (task.isCancelled) CacheProgress.Phase.CANCELLED else CacheProgress.Phase.FAILED)
            }
            main.post {
                if (cancellation !== task) return@post
                update(result)
                cancellation = null
                current = null
                job = null
                persist()
                startNext()
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission") // long: 前台服务可在通知权限未授予时运行；系统决定通知是否展示。
    private fun update(state: CacheProgress) {
        publish(state)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
    }

    private fun persist() {
        val pending = listOfNotNull(current) + queue.toList()
        val json = JSONArray().apply { pending.forEach { put(JSONObject().put("id", it.id).put("title", it.title)) } }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("queue", json.toString()).commit()
    }

    private fun notification(state: CacheProgress?): Notification {
        val open = Intent(this, DetailActivity::class.java).putExtra("dramaId", state?.id ?: current?.id)
            .putExtra("title", state?.title ?: current?.title).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val content = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EpisodeCacheService::class.java).setAction(STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cache_download)
            .setContentTitle(state?.title?.takeIf(String::isNotBlank)?.let { "正在缓存 · $it" } ?: "正在准备剧集缓存")
            .setContentText(state?.let { if (it.failed > 0) "${it.label} · ${it.failed} 集失败" else it.label } ?: "锁屏后继续缓存")
            .setContentIntent(content).setOnlyAlertOnce(true).setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(state?.total ?: 0, state?.cached ?: 0, state == null || state.total == 0)
            .addAction(R.drawable.ic_close, "停止缓存", stop)
            .build()
    }

    private fun cancelAll() {
        (listOfNotNull(current) + queue.toList()).forEach { request ->
            publish((states[request.id] ?: CacheProgress(request.id, request.title)).copy(phase = CacheProgress.Phase.CANCELLED))
        }
        cancellation?.cancel()
        cancellation = null
        job?.cancel(true)
        job = null
        current = null
        queue.clear()
        persist()
        releasePower()
        if (foregroundStarted) stopForeground(STOP_FOREGROUND_REMOVE)
        foregroundStarted = false
        stopSelf()
    }

    private fun releasePower() {
        main.removeCallbacks(renewWakeLock)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) { cancelAll() }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        // long: 非主动停止保留队列；系统恢复服务后仅重试未完成分集。
        cancellation?.cancel()
        cancellation = null
        job?.cancel(true)
        coordinator.shutdownNow()
        workers.shutdownNow()
        main.removeCallbacksAndMessages(null)
        releasePower()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "episode-cache"
        private const val NOTIFICATION_ID = 1201
        private const val PREFS = "episode-cache-queue"
        private const val STOP = "com.duanju.player.STOP_EPISODE_CACHE"
        private val states = LinkedHashMap<String, CacheProgress>()
        private val observers = LinkedHashSet<(CacheProgress) -> Unit>()
        internal fun state(id: String) = states[id]
        internal fun observe(observer: (CacheProgress) -> Unit): Closeable {
            observers.add(observer)
            return Closeable { observers.remove(observer) }
        }
        private fun publish(state: CacheProgress) {
            states[state.id] = state
            if (states.size > 100) states.entries.firstOrNull { !it.value.active }?.let { states.remove(it.key) }
            observers.toList().forEach { it(state) }
        }
        fun start(context: Context, id: String, title: String) {
            ContextCompat.startForegroundService(context, Intent(context, EpisodeCacheService::class.java)
                .putExtra("dramaId", id).putExtra("title", title))
        }
        fun stop(context: Context) {
            context.startService(Intent(context, EpisodeCacheService::class.java).setAction(STOP))
        }
    }
}
