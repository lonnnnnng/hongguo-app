package com.duanju.player.core

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** long: 只有完整成功且未取消的下载才能成为缓存，native 停止前保留它独占的临时文件。 */
object CacheDownload {
    private val publishLock = Any()
    private val timer = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "cache-write-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    /** long: Range 写入同步完成，整体限时必须从开始写入计时；退出写入后才能清理临时文件。 */
    fun write(
        outFile: File,
        cancellation: TaskCancellation,
        onTempFile: (File) -> Unit = {},
        timeoutMs: Long = TimeUnit.MINUTES.toMillis(10),
        skipExisting: Boolean = false,
        writer: (File, TaskCancellation) -> Unit
    ) {
        cancellation.check()
        val downloadLease = VideoCache.acquireDownload(outFile, cancellation)
        if (skipExisting && VideoCache.isComplete(outFile)) { downloadLease.close(); return }
        val task = TaskCancellation()
        val registration = cancellation.onCancel { task.cancel() }
        val expired = AtomicBoolean(false)
        // long: 可暂停的原生后台任务由每次网络请求的截止控制；暂停等待不消耗整集墙钟预算。
        val deadline = if (timeoutMs > 0) timer.schedule({ expired.set(true); task.cancel() }, timeoutMs, TimeUnit.MILLISECONDS) else null
        var tmp: File? = null
        var protection: java.io.Closeable? = null
        val targetProtection = VideoCache.protect(outFile)
        try {
            task.check()
            val (file, guard) = VideoCache.temporary(outFile.parentFile!!, outFile.name + ".")
            tmp = file
            protection = guard
            onTempFile(file)
            writer(file, task)
            task.check()
            if (!file.isFile || file.length() == 0L) throw IOException("缓存结果为空")
            cancellation.commit {
                task.commit {
                    synchronized(publishLock) {
                        // long: 已有完整产物优先，取消和迟到下载均不能覆盖它。
                        if (!VideoCache.isComplete(outFile) && !file.renameTo(outFile)) throw IOException("缓存写入失败")
                    }
                }
            }
        } catch (e: Exception) {
            cancellation.check()
            if (expired.get()) throw IOException("预取整体超时")
            throw e
        } finally {
            deadline?.cancel(false)
            registration.close()
            task.cancel()
            tmp?.delete()
            protection?.close()
            targetProtection.close()
            downloadLease.close()
        }
    }

    fun run(
        outFile: File,
        cancellation: TaskCancellation,
        onTempFile: (File) -> Unit = {},
        timeoutMs: Long = TimeUnit.MINUTES.toMillis(10),
        start: (File, (String?) -> Unit) -> (() -> Unit)
    ) {
        cancellation.check()
        val (tmp, protection) = VideoCache.temporary(outFile.parentFile!!, outFile.name + ".")
        val completed = CountDownLatch(1)
        val abandoned = AtomicBoolean(false)
        var error: String? = null
        var cancelNative: (() -> Unit)? = null
        var published = false
        try {
            onTempFile(tmp)
            cancellation.check()
            cancelNative = start(tmp) { failure ->
                error = failure
                completed.countDown()
                // long: 取消只发出停止信号；必须等 native 真正返回后再删除它仍可能写入的文件。
                if (abandoned.get()) tmp.delete()
                if (abandoned.get()) protection.close()
            }
            cancellation.onCancel(cancelNative).use {
                if (!completed.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("解密超时")
                cancellation.check()
                error?.let { throw IOException(it) }
                if (!tmp.isFile || tmp.length() == 0L) throw IOException("解密结果为空")
                cancellation.commit {
                    synchronized(publishLock) {
                        // long: 同一集即使有两个独立下载，也只能复用完整成品，不能覆盖另一个任务的产物。
                        if (outFile.isFile && outFile.length() > 0L) {
                            tmp.delete()
                        } else if (!tmp.renameTo(outFile)) {
                            throw IOException("缓存写入失败")
                        }
                    }
                }
                published = true
            }
        } finally {
            if (!published) {
                abandoned.set(true)
                cancelNative?.let { runCatching(it) }
                // long: 回调缺失时宁可保留隔离的残片，也不能删除仍由 native 持有的文件。
                if (cancelNative == null || completed.count == 0L) {
                    tmp.delete()
                    protection.close()
                }
            } else {
                protection.close()
            }
        }
    }
}
