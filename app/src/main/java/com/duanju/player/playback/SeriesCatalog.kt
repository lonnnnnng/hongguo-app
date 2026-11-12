package com.duanju.player.playback

import com.duanju.player.core.DirectClient
import com.duanju.player.core.TaskCancellation
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** long: 当前剧的详情只请求一次；缓存起播不等待刷新，在线切集共用结果，失败后允许重试。 */
class SeriesCatalog(private val load: (TaskCancellation) -> DirectClient.SeriesDetail,
    private val onLoaded: (DirectClient.SeriesDetail) -> Unit,
    initial: DirectClient.SeriesDetail? = null) : Closeable {
    private val executor = Executors.newSingleThreadExecutor()
    private val cancellation = TaskCancellation()
    // long: 换季已经取得的新目录直接复用，不能为首集取流再重复请求同一详情。
    private var future: Future<DirectClient.SeriesDetail>? = initial?.let { CompletableFuture.completedFuture(it) }
    @Volatile private var failed = false

    @Synchronized fun refresh(): Future<DirectClient.SeriesDetail> {
        cancellation.check()
        val current = future
        if (current != null && !failed) return current
        failed = false
        return executor.submit<DirectClient.SeriesDetail> {
            try {
                load(cancellation).also { cancellation.check(); onLoaded(it) }
            } catch (error: Exception) { failed = true; throw error }
        }.also { future = it }
    }

    fun get(): DirectClient.SeriesDetail = try { refresh().get() }
        catch (error: ExecutionException) { throw (error.cause as? Exception ?: error) }

    @Synchronized override fun close() {
        cancellation.cancel()
        future?.cancel(true)
        executor.shutdownNow()
    }
}
