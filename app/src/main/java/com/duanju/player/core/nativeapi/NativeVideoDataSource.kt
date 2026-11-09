// SPDX-License-Identifier: GPL-3.0-only
// Adapted from hongguoTV eea73e6 NativeVideoDataSource.kt; see root THIRD_PARTY_NOTICES.md.
package com.duanju.player.core.nativeapi

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NativeVideoDataSource(private val video: NativeRemoteVideo) : BaseDataSource(true) {
    private var position = 0L
    private var remaining = 0L
    private var buffer = byteArrayOf()
    private var offset = 0
    @Volatile private var opened = false
    private var uri: Uri? = null
    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        position = spec.position
        if (position > video.total) throw IOException("读取位置超出视频长度")
        remaining = if (spec.length == C.LENGTH_UNSET.toLong()) video.total - position else minOf(spec.length, video.total - position)
        uri = spec.uri
        buffer = byteArrayOf(); offset = 0; opened = true
        transferStarted(spec)
        return remaining
    }
    override fun read(target: ByteArray, targetOffset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!opened) throw IOException("播放读取已取消")
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        if (offset >= buffer.size) { buffer = video.read(position, minOf(512 * 1024L, remaining).toInt()); offset = 0 }
        if (!opened) throw IOException("播放读取已取消")
        if (buffer.isEmpty()) throw EOFException("视频分段意外结束")
        val count = minOf(length.toLong(), (buffer.size - offset).toLong(), remaining).toInt()
        buffer.copyInto(target, targetOffset, offset, offset + count)
        offset += count; position += count; remaining -= count
        bytesTransferred(count)
        return count
    }
    override fun getUri() = uri
    override fun close() {
        val wasOpen = opened
        opened = false
        video.cancelPending()
        buffer = byteArrayOf(); uri = null
        if (wasOpen) transferEnded()
    }
}
