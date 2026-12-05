package com.duanju.player.core

import android.content.Context
import java.io.File
import java.io.Closeable
import java.io.IOException
import java.util.Locale

/**
 * long: 播放缓存目录的大小统计覆盖完整 MP4 和原始分段/转封装临时文件；缓存由用户主动清理。
 *
 * 文件按 `${seriesId}_$episode.mp4` 命名，最后修改时间充当"最近访问时间"：
 * 播放命中缓存时调用 [touch] 刷新访问时间，便于用户查看缓存使用状态。
 */
object VideoCache {
    private val protectedFiles = HashMap<String, Int>()

    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    fun dir(context: Context): File = File(context.cacheDir, "direct").apply { mkdirs() }

    fun isComplete(file: File): Boolean = file.isFile && file.length() > 0L

    data class Identity(val device: Long, val inode: Long, val length: Long)
    fun identity(file: File): Identity? = runCatching {
        // long: 最近访问时间会被其他播放器刷新；成品用原子重命名发布，以 inode 区分同长度替换文件。
        android.system.Os.stat(file.absolutePath).let { Identity(it.st_dev, it.st_ino, it.st_size) }
    }.getOrNull()

    @Synchronized fun invalidate(file: File, expected: Identity): Boolean {
        // long: 旧播放器的错误不能删掉刚替换的新成品；移入隔离临时文件后，命中及发布会自然允许重下载。
        if (!file.exists()) return true
        if (identity(file) != expected) return false
        val quarantine = File.createTempFile(file.name + ".invalid.", ".tmp", file.parentFile)
        if (!file.renameTo(quarantine)) { quarantine.delete(); return false }
        quarantine.delete()
        return true
    }

    @Synchronized
    fun temporary(dir: File, prefix: String): Pair<File, Closeable> {
        // long: 创建和保护必须共用锁，用户主动清理时不能暴露尚未登记保护的空档。
        val file = File.createTempFile(prefix, ".tmp", dir)
        return file to protect(file)
    }

    /** long: 完整缓存不依赖任何上游接口；下载分支必须产生成品，残片不能被误判为命中。 */
    fun ensureAvailable(file: File, download: () -> Unit): Boolean {
        if (isComplete(file)) return true
        download()
        if (!isComplete(file)) throw IOException("缓存文件不完整")
        return false
    }

    @Synchronized
    fun protect(file: File): Closeable {
        val key = file.absolutePath
        protectedFiles[key] = (protectedFiles[key] ?: 0) + 1
        var closed = false
        return Closeable {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    val remaining = (protectedFiles[key] ?: 1) - 1
                    if (remaining == 0) protectedFiles.remove(key) else protectedFiles[key] = remaining
                }
            }
        }
    }

    /** long: 原始分段与转封装临时文件也占磁盘，统计时与完整 MP4 一并展示。 */
    fun sizeBytes(context: Context): Long = sizeBytes(dir(context))

    fun sizeBytes(dir: File): Long = cachedFiles(dir).sumOf { it.length() }

    /** 播放命中缓存时刷新访问时间，显示缓存最近使用状态。 */
    fun touch(file: File) {
        if (file.exists()) runCatching { file.setLastModified(System.currentTimeMillis()) }
    }

    /** 清空视频缓存（含半成品 .tmp），返回释放的字节数。CA 证书等辅助文件保留。 */
    @Synchronized
    fun clear(context: Context): Long {
        val dir = dir(context)
        var freed = 0L
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.absolutePath in protectedFiles) return@forEach
            if (!file.name.endsWith(".mp4") && !file.name.endsWith(".tmp")) return@forEach
            val length = file.length()
            if (file.delete()) freed += length
        }
        return freed
    }

    private fun cachedFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && (it.name.endsWith(".mp4") || it.name.endsWith(".tmp") || it.name.endsWith(".part") || it.name.startsWith("checkpoint.json")) }.toList()

    @Synchronized fun isProtected(file: File): Boolean = protectedFiles.keys.any {
        it == file.absolutePath || it.startsWith(file.absolutePath + File.separator) || file.absolutePath.startsWith(it + File.separator)
    }

    @Synchronized fun deleteManaged(file: File): Boolean {
        if (isProtected(file)) return false
        return !file.exists() || if (file.isDirectory) file.deleteRecursively() else file.delete()
    }

    private val downloads = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock>()
    fun acquireDownload(file: File, cancellation: TaskCancellation? = null): Closeable {
        val lock = downloads.getOrPut(file.absolutePath) { java.util.concurrent.locks.ReentrantLock() }
        while (!lock.tryLock(100, java.util.concurrent.TimeUnit.MILLISECONDS)) cancellation?.check()
        try { cancellation?.check() } catch (error: Exception) { lock.unlock(); throw error }
        return Closeable { lock.unlock() }
    }

    /** 单个文件大小展示（保留一位小数，例如 `8.1 MB`）。 */
    fun formatSize(bytes: Long): String = when {
        bytes >= GB -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / GB)
        bytes >= MB -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / MB)
        bytes >= 1024 -> String.format(Locale.US, "%.0f KB", bytes.toDouble() / 1024)
        else -> "$bytes B"
    }

    fun format(bytes: Long): String = when {
        bytes >= GB -> String.format(Locale.US, "%.1f GB", bytes.toDouble() / GB)
        bytes >= MB -> String.format(Locale.US, "%.0f MB", bytes.toDouble() / MB)
        else -> String.format(Locale.US, "%.0f KB", bytes.toDouble() / 1024)
    }

}
