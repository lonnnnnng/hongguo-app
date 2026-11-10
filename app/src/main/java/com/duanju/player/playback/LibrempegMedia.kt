package com.duanju.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.AacUtil
import androidx.media3.extractor.AvcConfig
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.HevcConfig
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.util.Base64

/** long: native 输出压缩样本，标准 ProgressiveMediaPeriod 继续管理 SampleQueue、背压和时钟。 */
@UnstableApi
class LibrempegMedia(private var url: String, private var spade: String?, private val caFile: String,
    private val cache: LibrempegSession.RangeCache? = null) : Closeable {
    private val lock = Any()
    private var closed = false
    private var active: LibrempegSession? = null

    private fun open(): LibrempegSession {
        val session = LibrempegSession()
        val input = synchronized(lock) {
            if (closed) { session.close(); throw IOException("播放任务已取消") }
            active?.close()
            active = session
            url to spade
        }
        try { session.open(input.first, input.second, caFile, cache, false); return session }
        catch (error: Exception) { session.close(); throw error }
    }

    override fun close() = synchronized(lock) {
        closed = true
        active?.close()
        active = null
        url = ""
        spade = null
    }

    fun source(item: MediaItem): ProgressiveMediaSource {
        val bridge = PacketExtractor()
        return ProgressiveMediaSource.Factory(DataSource.Factory { SessionSource(bridge) },
            ProgressiveMediaExtractor.Factory { bridge })
            // long: native 读包失败后不能按虚构字节偏移自动重试，否则会丢包或重复提交时间轴。
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
            }).createMediaSource(item)
    }

    private inner class SessionSource(private val bridge: PacketExtractor) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var session: LibrempegSession? = null
        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            uri = dataSpec.uri
            session = this@LibrempegMedia.open()
            bridge.session = session
            bridge.transferred = { bytesTransferred(it) }
            transferStarted(dataSpec)
            // long: DataSpec 属于样本桥的逻辑流，真实 Range 坐标完全由 libavformat/AVIO 管理。
            return C.LENGTH_UNSET.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            throw IOException("压缩样本必须通过原生提取器读取")
        override fun getUri() = uri
        override fun close() {
            val current = session
            session = null
            current?.close()
            synchronized(lock) { if (active === current) active = null }
            if (current != null) transferEnded()
            uri = null
        }
    }

    private class PacketExtractor : ProgressiveMediaExtractor {
        var session: LibrempegSession? = null
        var transferred: (Int) -> Unit = {}
        private var position = 0L
        private var tracks: List<MediaTrack> = emptyList()
        private var outputs: List<TrackOutput> = emptyList()
        private var pendingSeekUs: Long? = null
        override fun init(dataReader: DataReader, uri: Uri, responseHeaders: Map<String, List<String>>,
                          position: Long, length: Long, output: ExtractorOutput) {
            this.position = position
            val metadata = parseMetadata(checkNotNull(session).metadata())
            if (tracks.isNotEmpty() && metadata.tracks != tracks) throw IOException("定位后的媒体轨道已变化")
            tracks = metadata.tracks
            if (outputs.isEmpty()) {
                outputs = tracks.map { track -> output.track(track.index, track.type).also { it.format(track.format) } }
                output.endTracks()
                output.seekMap(object : SeekMap {
                    override fun isSeekable() = metadata.durationUs > 0
                    override fun getDurationUs() = metadata.durationUs
                    override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0))
                })
            }
        }
        override fun release() {
            session?.close(); session = null
            outputs = emptyList(); tracks = emptyList(); pendingSeekUs = null
        }
        override fun disableSeekingOnMp3Streams() = Unit
        override fun getCurrentInputPosition() = position
        override fun seek(position: Long, seekTimeUs: Long) { this.position = position; pendingSeekUs = seekTimeUs }
        override fun read(positionHolder: PositionHolder): Int {
            val current = session ?: throw IOException("媒体会话不可用")
            pendingSeekUs?.let { if (it > 0) current.seek(it); pendingSeekUs = null }
            val packet = current.read() ?: return Extractor.RESULT_END_OF_INPUT
            val track = tracks.getOrNull(packet.track) ?: throw IOException("媒体样本轨道不匹配")
            val data = annexB(packet.data, track.nalLength)
            val output = outputs[packet.track]
            output.sampleData(ParsableByteArray(data), data.size)
            output.sampleMetadata(packet.timeUs, if (packet.flags and 1 != 0) C.BUFFER_FLAG_KEY_FRAME else 0,
                data.size, 0, null)
            position += packet.data.size
            transferred(packet.data.size)
            return Extractor.RESULT_CONTINUE
        }
    }

    internal data class MediaTrack(val index: Int, val type: Int, val format: Format, val nalLength: Int)
    internal data class Metadata(val durationUs: Long, val tracks: List<MediaTrack>)

    companion object {
        internal fun parseMetadata(raw: String): Metadata {
            val root = JSONObject(raw)
            val entries = root.getJSONArray("tracks")
            if (entries.length() !in 1..16) throw IOException("媒体轨道数量异常")
            val tracks = (0 until entries.length()).map { index ->
                val row = entries.getJSONObject(index)
                if (row.getInt("index") != index) throw IOException("媒体轨道编号异常")
                val extra = Base64.getDecoder().decode(row.getString("extra"))
                val builder = Format.Builder().setId(index.toString())
                var nalLength = 0
                val codec = row.getString("codec")
                val type = if (codec == "aac") C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_VIDEO
                if (type == C.TRACK_TYPE_VIDEO) {
                    val sar = if (row.optInt("sarNum") > 0 && row.optInt("sarDen") > 0)
                        row.getInt("sarNum").toFloat() / row.getInt("sarDen") else 1f
                    builder.setWidth(row.getInt("width")).setHeight(row.getInt("height"))
                        .setRotationDegrees(row.optInt("rotation")).setPixelWidthHeightRatio(sar)
                }
                when (codec) {
                    "hevc" -> {
                        val config = HevcConfig.parse(ParsableByteArray(extra))
                        nalLength = config.nalUnitLengthFieldLength
                        builder.setSampleMimeType(MimeTypes.VIDEO_H265).setCodecs(config.codecs)
                            .setInitializationData(config.initializationData)
                            .setMaxNumReorderSamples(config.maxNumReorderPics)
                            .setColorInfo(ColorInfo.Builder().setColorSpace(config.colorSpace)
                                .setColorRange(config.colorRange).setColorTransfer(config.colorTransfer)
                                .setLumaBitdepth(config.bitdepthLuma).setChromaBitdepth(config.bitdepthChroma).build())
                    }
                    "h264" -> {
                        val config = AvcConfig.parse(ParsableByteArray(extra))
                        nalLength = config.nalUnitLengthFieldLength
                        builder.setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs(config.codecs)
                            .setInitializationData(config.initializationData)
                            .setMaxNumReorderSamples(config.maxNumReorderFrames)
                            .setColorInfo(ColorInfo.Builder().setColorSpace(config.colorSpace)
                                .setColorRange(config.colorRange).setColorTransfer(config.colorTransfer)
                                .setLumaBitdepth(config.bitdepthLuma).setChromaBitdepth(config.bitdepthChroma).build())
                    }
                    // long: BVC2 保持四字节长度前缀；bv2C 只供转封装，不能作为 NAL 初始化数据。
                    "bvc2" -> builder.setSampleMimeType("video/x-bytevc2")
                    "aac" -> {
                        val config = AacUtil.parseAudioSpecificConfig(extra)
                        builder.setSampleMimeType(MimeTypes.AUDIO_AAC).setCodecs(config.codecs)
                            .setSampleRate(config.sampleRateHz).setChannelCount(config.channelCount)
                            .setInitializationData(listOf(extra))
                    }
                    else -> throw IOException("不支持的媒体编码：$codec")
                }
                MediaTrack(index, type, builder.build(), nalLength)
            }
            val duration = root.getLong("durationUs").takeIf { it > 0 } ?: C.TIME_UNSET
            return Metadata(duration, tracks)
        }

        internal fun annexB(data: ByteArray, lengthField: Int): ByteArray {
            if (lengthField == 0) return data
            if (lengthField !in 1..4) throw IOException("NAL 长度字段无效")
            val output = ByteArrayOutputStream(data.size)
            var offset = 0
            while (offset < data.size) {
                if (data.size - offset < lengthField) throw IOException("NAL 长度字段截断")
                var length = 0L
                repeat(lengthField) { length = (length shl 8) or (data[offset++].toLong() and 255) }
                if (length <= 0 || length > data.size - offset) throw IOException("NAL 样本越界")
                if (output.size().toLong() + 4 + length > 32L * 1024 * 1024) throw IOException("NAL 转换超过样本上限")
                output.write(byteArrayOf(0, 0, 0, 1))
                output.write(data, offset, length.toInt())
                offset += length.toInt()
            }
            return output.toByteArray()
        }
    }
}
