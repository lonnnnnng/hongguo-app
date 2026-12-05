package com.duanju.player.playback

import android.content.Context
import com.duanju.player.cache.CacheSpaceException
import com.duanju.player.cache.CacheState
import com.duanju.player.cache.ResumableTransfer
import com.duanju.player.cache.TransferProgress
import com.duanju.player.core.CacheDownload
import com.duanju.player.core.CacheMeta
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.VideoCache
import com.duanju.player.core.nativeapi.NewApiClient
import java.io.File
import java.io.RandomAccessFile

/** long: 持久分段只负责续传，完整 MP4 继续经现有解密/转封装和原子发布，播放器无需转换格式。 */
internal object EpisodeCacheDownloader {
    fun download(context: Context, seriesId: String, chapters: List<com.duanju.player.core.DirectClient.SeriesEpisode>,
        episode: Int, cancellation: TaskCancellation, progress: (TransferProgress) -> Unit = {}) {
        val app=context.applicationContext
        val output=File(VideoCache.dir(app),"${seriesId}_$episode.mp4")
        VideoCache.acquireDownload(output, cancellation).use {
            cancellation.check()
            if(VideoCache.isComplete(output)) return
            VideoCache.protect(output).use {
                val partial=partial(app,seriesId,episode)
                VideoCache.protect(partial).use {
                    val videoId=NewApiClient.episodeVideoId(chapters,episode)
                    progress(TransferProgress(CacheState.PREPARING))
                    val media=NewApiClient.playback(seriesId,videoId,cancellation=cancellation)
                    val raw=ResumableTransfer.download(media.url,"$videoId|${media.quality}|${media.spadeA.orEmpty()}",partial,cancellation) { bytes,total,speed ->
                        progress(TransferProgress(CacheState.DOWNLOADING,bytes,total,speed,media.quality))
                    }
                    cancellation.check()
                    if(output.parentFile!!.usableSpace<raw.length()+2*1024*1024) throw CacheSpaceException()
                    progress(TransferProgress(CacheState.FINALIZING,raw.length(),raw.length(),quality=media.quality))
                    CacheDownload.write(output,cancellation,timeoutMs=0) { temporary,task ->
                        LibrempegSession().use { session ->
                            task.onCancel { session.cancel() }.use {
                                session.open(raw.absolutePath,if(media.encrypted) media.spadeA else null,MediaTrustRoots.snapshot(app).absolutePath)
                                session.remux(temporary.absolutePath)
                                task.check()
                                RandomAccessFile(temporary,"rw").use { it.fd.sync() }
                            }
                        }
                    }
                    cancellation.check()
                    CacheMeta.put(app,output,media.quality)
                    partial.deleteRecursively()
                }
            }
        }
    }
    fun partial(context: Context,id:String,episode:Int)=File(VideoCache.dir(context),"resume/${id}_$episode")
}
