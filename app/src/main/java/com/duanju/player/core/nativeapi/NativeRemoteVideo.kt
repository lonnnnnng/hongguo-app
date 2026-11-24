// SPDX-License-Identifier: GPL-3.0-only
// Adapted from hongguoTV eea73e6 NativeRemoteVideo.kt; see root THIRD_PARTY_NOTICES.md.
package com.duanju.player.core.nativeapi

import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal fun nativeAllowedMediaUrl(value: String): Boolean = try {
    val uri = URI(value)
    uri.host != null && uri.rawUserInfo == null &&
        (uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost", "[::1]", "::1")))
} catch (_: Exception) { false }

/** long: CDN 可把 Range 请求迁到签名 HTTPS 地址，限制次数并拒绝 HTTPS 降级。 */
internal fun nativeMediaRedirect(current: URI, location: String): URI? = try {
    val target = current.resolve(location).normalize()
    if (!nativeAllowedMediaUrl(target.toASCIIString()) || target.rawFragment != null ||
        (current.scheme.equals("https", true) && !target.scheme.equals("https", true))) null
    else target
} catch (_: Exception) { null }

/** One playback session; all blocking work runs on IO / Media3's loader thread. */
class NativeRemoteVideo(private val url: String, private var spade: String?) : Closeable {
    private data class Ready(val key: ByteArray?, val metadata: NativeMediaCrypto.Prepared?, val prefix: ByteArray)
    private data class Range(val bytes: ByteArray, val total: Long)
    private val connections = mutableSetOf<HttpURLConnection>()
    @Volatile private var closed = false
    @Volatile private var ready: Ready? = null
    @Volatile var total = 0L
        private set

    private fun checkOpen() { if (closed) throw IOException("播放请求已取消") }

    private fun range(start: Long, end: Long): Range {
        checkOpen()
        require(start >= 0 && end >= start && end - start < MAX_METADATA)
        var current = URI(url)
        val active = AtomicReference<HttpURLConnection?>()
        val expired = AtomicBoolean(false)
        // Total deadline also bounds redirect chains and a server which sends one byte before each read timeout.
        val deadline = timer.schedule({ expired.set(true); active.get()?.disconnect() }, 30, TimeUnit.SECONDS)
        try {
            repeat(MAX_REDIRECTS + 1) { redirectCount ->
                checkOpen()
                if (expired.get()) throw IOException("视频分段读取超时")
                val connection = current.toURL().openConnection() as HttpURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.instanceFollowRedirects = false
                connection.setRequestProperty("Range", "bytes=$start-$end")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Referer", "https://novel.snssdk.com/")
                synchronized(connections) { checkOpen(); connections += connection }
                active.set(connection)
                try {
                    val status = connection.responseCode
                    if (expired.get()) throw IOException("视频分段读取超时")
                    if (status in REDIRECT_STATUSES) {
                        val target = connection.getHeaderField("Location")?.let { nativeMediaRedirect(current, it) }
                        if (redirectCount == MAX_REDIRECTS || target == null) throw IOException("视频分段重定向无效")
                        current = target
                        return@repeat
                    }
                    if (status != 206) throw IOException("视频分段 HTTP $status")
                    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
                        .matchEntire(connection.getHeaderField("Content-Range").orEmpty())
                        ?: throw IOException("视频分段响应异常")
                    val begin = match.groupValues[1].toLongOrNull()
                    val finish = match.groupValues[2].toLongOrNull()
                    val full = match.groupValues[3].toLongOrNull() ?: throw IOException("视频总长度异常")
                    val last = minOf(end, full - 1)
                    if (full <= 0 || start >= full || begin != start || finish != last) throw IOException("视频分段范围不匹配")
                    if (total != 0L && total != full) throw IOException("视频资源长度已变化")
                    val size = (last - start + 1).toInt()
                    val declared = connection.getHeaderField("Content-Length")
                    if (declared != null && declared.toLongOrNull() != size.toLong()) throw IOException("视频分段声明长度不匹配")
                    val encoding = connection.getHeaderField("Content-Encoding")
                    if (encoding != null && !encoding.equals("identity", true)) throw IOException("不支持的分段内容编码")
                    val bytes = ByteArray(size)
                    connection.inputStream.use { input ->
                        var offset = 0
                        while (offset < size) {
                            checkOpen()
                            val n = input.read(bytes, offset, size - offset)
                            if (n <= 0) throw IOException("视频分段截断")
                            offset += n
                        }
                        if (input.read() != -1) throw IOException("视频分段长度超出声明")
                    }
                    checkOpen()
                    return Range(bytes, full)
                } finally {
                    synchronized(connections) { connections -= connection }
                    active.compareAndSet(connection, null)
                    connection.disconnect()
                }
            }
            throw IOException("视频分段重定向次数过多")
        } catch (e: Exception) {
            // Do not attach transport exceptions: their messages can contain signed CDN URLs.
            val safe = if (e is IOException && e.message?.startsWith("视频") == true) e.message else "视频分段读取失败或超时"
            throw IOException(if (closed) "播放请求已取消" else safe)
        } finally {
            deadline.cancel(false)
            active.getAndSet(null)?.let { connection ->
                synchronized(connections) { connections -= connection }
                connection.disconnect()
            }
        }
    }

    @Synchronized fun prepare(): NativeRemoteVideo {
        checkOpen()
        if (ready != null) return this
        require(nativeAllowedMediaUrl(url)) { "媒体地址必须为 HTTPS 或本机地址" }
        try {
            val key = spade?.let { try { NativeMediaCrypto.deriveKey(it) } catch (_: Exception) { throw IOException("内容密钥格式异常") } }
            val first = range(0, 256 * 1024 - 1L)
            total = first.total
            // long: 明文 MP4 也复用严格 Range 校验和完整预取；没有加密标记时不解析 CENC 索引。
            if (key == null) {
                synchronized(connections) { checkOpen(); ready = Ready(null, null, first.bytes) }
                return this
            }
            val end = NativeMediaCrypto.headerEnd(first.bytes, total)
            require(end <= MAX_METADATA)
            val header = if (end > first.bytes.size) first.bytes + range(first.bytes.size.toLong(), end - 1L).bytes
                else first.bytes.copyOf(end)
            val metadata = try { NativeMediaCrypto.prepare(header, key) } catch (_: Exception) { throw IOException("视频加密索引无效或不支持") }
            if (metadata.samples.any { it.start < 0 || it.end <= it.start || it.end > total }) throw IOException("视频样本超出资源大小")
            synchronized(connections) { checkOpen(); ready = Ready(key, metadata, first.bytes) }
            return this
        } finally { spade = null }
    }

    fun read(start: Long, length: Int): ByteArray {
        checkOpen()
        require(start >= 0 && length in 1..1024 * 1024)
        val state = ready ?: throw IOException("视频尚未准备")
        if (start >= total) return byteArrayOf()
        val end = start + minOf(length.toLong(), total - start)
        val available = (minOf(end, state.prefix.size.toLong()) - start).coerceAtLeast(0).toInt()
        val first = if (available > 0) state.prefix.copyOfRange(start.toInt(), start.toInt() + available) else byteArrayOf()
        val raw = if (start + available < end) first + range(start + available, end - 1).bytes else first
        checkOpen()
        return if (state.key != null && state.metadata != null) NativeMediaCrypto.decrypt(raw, start, state.key, state.metadata) else raw
    }

    /** DataSource.close cancels a loader read but leaves the session reusable for seeking. */
    fun cancelPending() { synchronized(connections) { connections.toList().forEach { it.disconnect() } } }
    override fun close() {
        synchronized(connections) {
            closed = true
            ready = null
            spade = null
            connections.toList().forEach { it.disconnect() }
            connections.clear()
        }
    }

    companion object {
        private const val MAX_METADATA = 8 * 1024 * 1024
        private const val MAX_REDIRECTS = 5
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "media-range-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
