package com.duanju.player.playback

import android.content.Context
import com.duanju.player.core.DirectClient
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.VideoCache
import java.io.File
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService

internal data class CacheProgress(
    val id: String, val title: String, val cached: Int = 0, val total: Int = 0,
    val failed: Int = 0, val phase: Phase = Phase.QUEUED
) {
    enum class Phase { QUEUED, LOADING, RUNNING, DONE, FAILED, CANCELLED }
    val active: Boolean get() = phase in listOf(Phase.QUEUED, Phase.LOADING, Phase.RUNNING)
    val label: String get() = when (phase) {
        Phase.QUEUED -> "等待缓存"
        Phase.LOADING -> "准备缓存"
        Phase.RUNNING -> "缓存中 $cached/$total"
        Phase.DONE -> "已缓存 $cached 集"
        Phase.FAILED -> if (total == 0) "缓存失败 · 重试" else "已缓存 $cached/$total · 重试"
        Phase.CANCELLED -> "缓存已停止"
    }
}

/** long: 全应用共用服务的八个下载线程；完成数只统计成功成品，失败集留给下次补齐。 */
internal class CacheBatch(
    private val context: Context,
    private val workers: ExecutorService,
    private val download: (String, List<DirectClient.SeriesEpisode>, Int, TaskCancellation) -> Unit
) {
    fun run(detail: DirectClient.SeriesDetail, cancellation: TaskCancellation, progress: (CacheProgress) -> Unit): CacheProgress {
        val episodes = detail.list.filterNot { it.disabled }.distinctBy { it.index }
        fun cached(episode: DirectClient.SeriesEpisode) = VideoCache.isComplete(File(VideoCache.dir(context), "${detail.id}_${episode.index}.mp4"))
        val pending = episodes.filterNot(::cached)
        var state = CacheProgress(detail.id, detail.title, episodes.size - pending.size, episodes.size, phase = CacheProgress.Phase.RUNNING)
        progress(state)
        val completed = ExecutorCompletionService<Boolean>(workers)
        val futures = pending.map { episode ->
            completed.submit(java.util.concurrent.Callable {
                cancellation.check()
                try {
                    if (!cached(episode)) download(detail.id, detail.list, episode.index, cancellation)
                    cancellation.check()
                    check(cached(episode)) { "未生成完整缓存" }
                    true
                } catch (error: Exception) {
                    cancellation.check()
                    android.util.Log.w("EpisodeCache", "第${episode.index}集缓存失败", error)
                    false
                }
            })
        }
        try {
            repeat(pending.size) {
                cancellation.check()
                val success = completed.take().get()
                cancellation.check()
                state = state.copy(cached = state.cached + if (success) 1 else 0, failed = state.failed + if (success) 0 else 1)
                progress(state)
            }
            return state.copy(phase = if (state.failed == 0 && episodes.isNotEmpty()) CacheProgress.Phase.DONE else CacheProgress.Phase.FAILED)
        } finally {
            futures.forEach { it.cancel(true) }
        }
    }
}
