package com.duanju.player.playback

import android.content.Context
import com.duanju.player.BuildConfig
import com.duanju.player.core.CacheDownload
import com.duanju.player.core.CacheMeta
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.VideoCache
import com.duanju.player.core.nativeapi.NativeRemoteVideo
import com.duanju.player.core.nativeapi.NewApiClient
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile

/** long: 详情页整季下载与播放器预取共用同一分集文件和原子发布规则，后续起播直接命中 MP4。 */
object EpisodeCacheDownloader {
    fun download(
        context: Context,
        seriesId: String,
        chapters: List<com.duanju.player.core.DirectClient.SeriesEpisode>,
        episode: Int,
        cancellation: TaskCancellation
    ) {
        cancellation.check()
        val app = context.applicationContext
        val output = File(VideoCache.dir(app), "${seriesId}_$episode.mp4")
        // long: 先验完整成品，再解析播放地址；重复点击、播放预取并行时不重复请求或覆盖缓存。
        if (VideoCache.isComplete(output)) return
        val videoId = NewApiClient.episodeVideoId(chapters, episode)
        val media = NewApiClient.playback(seriesId, videoId, cancellation = cancellation)
        CacheDownload.write(output, cancellation, timeoutMs = 0) { temporary, task ->
            if (BuildConfig.LIBREMPEG_MEDIA) {
                LibrempegSession().use { session ->
                    task.onCancel { session.cancel() }.use {
                        // long: 主动整季缓存独立于播放页预取门禁，锁屏时不能被播放器的后台暂停策略卡住。
                        session.open(media.url, if (media.encrypted) media.spadeA else null,
                            MediaTrustRoots.snapshot(app).absolutePath, null, false)
                        session.remux(temporary.absolutePath)
                        task.check()
                        RandomAccessFile(temporary, "rw").use { it.fd.sync() }
                    }
                }
            } else {
                val remote = NativeRemoteVideo(media.url, if (media.encrypted) media.spadeA else null)
                val registration = task.onCancel { remote.close() }
                try {
                    remote.prepare()
                    FileOutputStream(temporary).use { outputStream ->
                        var position = 0L
                        while (position < remote.total) {
                            task.check()
                            val length = minOf(512 * 1024L, remote.total - position).toInt()
                            val bytes = remote.read(position, length)
                            if (bytes.isEmpty()) throw java.io.IOException("Range 预取提前结束")
                            outputStream.write(bytes)
                            position += bytes.size
                        }
                        outputStream.fd.sync()
                    }
                } finally {
                    registration.close()
                    remote.close()
                }
            }
        }
        cancellation.check()
        CacheMeta.put(app, output, media.quality)
    }
}
