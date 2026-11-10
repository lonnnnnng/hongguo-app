package com.duanju.player.playback

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import java.io.EOFException

/** long: 只把本地源读取/容器损坏交给缓存恢复，解码器能力与 Surface 故障不能靠重复下载修复。 */
object CachedPlaybackRecovery {
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun shouldInvalidate(error: PlaybackException): Boolean {
        if (error is ExoPlaybackException && error.type != ExoPlaybackException.TYPE_SOURCE) return false
        return error.errorCode in setOf(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) ||
            // long: App 只发布 MP4 成品，连容器签名都不识别说明缓存不是完整 MP4；普通 unsupported 仍保留。
            (error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
                error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException) ||
            (error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
                generateSequence(error.cause) { it.cause }.take(8).any { it is EOFException })
    }
}
