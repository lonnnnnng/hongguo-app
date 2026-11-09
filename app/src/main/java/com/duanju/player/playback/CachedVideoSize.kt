package com.duanju.player.playback

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import com.duanju.player.playback.mp4.Mp4Extractor
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.roundToInt

/** long: 缓存与实际播放复用同一套 BVC2 容器解析，获取布局信息不需要加载原生解码器。 */
@UnstableApi
object CachedVideoSize {
    fun probe(file: File): Pair<Int, Int>? {
        if (!file.isFile || file.length() == 0L) return null
        val extractor = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_READ_TRACK_METADATA_ONLY)
        return try {
            RandomAccessFile(file, "r").use { source ->
                val length = source.length()
                var readBytes = 0L
                fun input(position: Long): DefaultExtractorInput {
                    if (position !in 0..length) throw IOException("缓存索引偏移越界")
                    source.seek(position)
                    return DefaultExtractorInput({ buffer, offset, count ->
                        if (Thread.currentThread().isInterrupted || readBytes + count > 8L * 1024 * 1024) {
                            throw IOException("缓存尺寸探测取消或超过读取上限")
                        }
                        source.read(buffer, offset, count).also { if (it > 0) readBytes += it }
                    }, position, length)
                }
                // long: 缓存固定为 MP4，直接解析 atom；通用 sniff 会 peek 小型 mdat，平白读取视频载荷。
                var currentInput = input(0)
                val output = MetadataOutput()
                extractor.init(output)
                val next = PositionHolder()
                // long: 未识别的块只 seek 跳过；限制循环次数，异常缓存不应延长播放准备。
                repeat(1024) {
                    when (extractor.read(currentInput, next)) {
                        Extractor.RESULT_END_OF_INPUT -> return output.size
                        Extractor.RESULT_SEEK -> currentInput = input(next.position)
                        Extractor.RESULT_CONTINUE -> Unit
                    }
                }
                null
            }
        } catch (e: Exception) {
            Log.d("CachedVideoSize", "缓存尺寸探测失败 ${file.name}: ${e.message}")
            null
        } finally {
            extractor.release()
        }
    }

    /** long: 元数据和首帧回调都以展示宽高布局，避免旋转或非方形像素导致缓存起播时跳变。 */
    fun displaySize(width: Int, height: Int, rotation: Int, pixelRatio: Float): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        val ratio = pixelRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
        val displayWidth = (width.toDouble() * ratio).takeIf { it <= Int.MAX_VALUE } ?: return null
        val scaledWidth = displayWidth.roundToInt().coerceAtLeast(1)
        return if (((rotation % 360) + 360) % 180 == 90) height to scaledWidth else scaledWidth to height
    }

    private class MetadataOutput : ExtractorOutput {
        var size: Pair<Int, Int>? = null
        override fun track(id: Int, type: Int): TrackOutput {
            val discard = DiscardingTrackOutput()
            return object : TrackOutput by discard {
                override fun format(format: Format) {
                    if (type == C.TRACK_TYPE_VIDEO && size == null) {
                        size = displaySize(format.width, format.height, format.rotationDegrees, format.pixelWidthHeightRatio)
                    }
                }
            }
        }
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }
}
