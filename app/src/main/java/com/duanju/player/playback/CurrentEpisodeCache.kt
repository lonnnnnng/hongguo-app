package com.duanju.player.playback

import android.content.Context
import android.util.Log
import com.duanju.player.AppSettings
import com.duanju.player.core.CacheDownload
import com.duanju.player.core.CacheMeta
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.VideoCache
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** long: 当前集缓存独立于下集开关；播放源跨 seek 共享分段，后台只补未下载的洞。 */
class CurrentEpisodeCache private constructor(
    private val context: Context,
    private val target: File,
    private val url: String,
    private val spade: String?,
    private val caFile: String,
    private val quality: Int,
    val range: LibrempegSession.RangeCache,
    private val protection: Closeable,
    private val complete: (File) -> Unit
) : Closeable {
    private val cancellation = TaskCancellation()
    private var started = false
    private var closed = false
    private var finished = false
    @Volatile var state = "collecting"
        private set

    @Synchronized
    fun start() {
        if (started || closed) return
        if (progress()?.getOrNull(2) == 1L) { state = "failed"; return }
        started = true
        Log.i("PlaybackCache", "event=start file=${target.name}")
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            try {
                CacheDownload.write(target, cancellation, timeoutMs = 0) { tmp, task ->
                    val raw = LibrempegSession().use { session ->
                        task.onCancel { session.cancel() }.use {
                            session.open(url, spade, caFile, range, true)
                            session.completeCache()
                        }
                    }
                    task.check()
                    state = "finalizing"
                    Log.i("PlaybackCache", "event=finalizing file=${target.name}")
                    // long: 全部原始分段已刷盘，离线解密转封装不再请求 CDN，也不占用播放的 demux 游标。
                    LibrempegSession().use { session ->
                        task.onCancel { session.cancel() }.use {
                            session.open(raw, spade, caFile, range, false)
                            session.remux(tmp.absolutePath)
                            task.check()
                            RandomAccessFile(tmp, "rw").use { it.fd.sync() }
                        }
                    }
                }
                cancellation.check()
                CacheMeta.put(context, target, quality)
                VideoCache.trim(target.parentFile!!, VideoCache.mbToBytes(AppSettings.cacheLimitMb(context)), setOf(target.name))
                state = "complete"
                Log.i("PlaybackCache", "event=complete file=${target.name} bytes=${target.length()}")
                complete(target)
            } catch (error: Exception) {
                state = if (cancellation.isCancelled) "cancelled" else "failed"
                // long: 磁盘、补洞或转封装错误只结束缓存任务，当前在线会话继续读取和播放。
                Log.w("PlaybackCache", "event=$state file=${target.name}", error)
            } finally {
                synchronized(this) {
                    finished = true
                    if (closed) protection.close()
                }
            }
        }, "current-episode-cache").start()
    }

    fun progress(): LongArray? = runCatching { range.status() }.getOrNull()

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cancellation.cancel()
        range.close()
        if (!started || finished) protection.close()
    }

    companion object {
        fun create(context: Context, target: File, url: String, spade: String?, caFile: String,
                   quality: Int, complete: (File) -> Unit): CurrentEpisodeCache? {
            var raw: File? = null
            var protection: Closeable? = null
            return try {
                val (file, guard) = VideoCache.temporary(target.parentFile!!, target.name + ".range.")
                raw = file
                protection = guard
                // long: 单个原始资源最多占预算一半，为明文成品保留转换空间；超限仅停缓存，不停播放。
                val limit = VideoCache.mbToBytes(AppSettings.cacheLimitMb(context)) / 2
                val range = LibrempegSession.RangeCache(raw.absolutePath, url, limit)
                CurrentEpisodeCache(context.applicationContext, target, url, spade, caFile, quality, range, protection, complete)
            } catch (error: Exception) {
                raw?.delete()
                protection?.close()
                Log.w("PlaybackCache", "event=unavailable file=${target.name}", error)
                null
            }
        }
    }
}
