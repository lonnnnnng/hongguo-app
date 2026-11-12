package com.duanju.player

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import java.io.Closeable
import java.io.IOException

/** long: 正式包也保留播放链路证据，区分未选视频轨道、解码未出帧和首帧被界面丢弃。 */
@UnstableApi
internal class PlaybackDiagnostics(
    private val player: ExoPlayer,
    private val viewState: () -> String
) : AnalyticsListener, Closeable {
    private val handler = Handler(Looper.getMainLooper())
    private var attempt = "none"
    private var startedAt = 0L
    private var sourceAt = 0L
    private var source = "pending"
    private var firstFrameAccepted = false
    private var watchIndex = 0
    private val checkpoints = longArrayOf(5_000, 15_000, 30_000, 60_000)
    private val firstFrameWatch = object : Runnable {
        override fun run() {
            if (firstFrameAccepted || attempt == "none") return
            snapshot("first_frame_wait")
            watchIndex++
            if (watchIndex < checkpoints.size) {
                handler.postDelayed(this, (startedAt + checkpoints[watchIndex] - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            }
        }
    }

    init {
        player.addAnalyticsListener(this)
        Log.i(TAG, "diagnostics=v1 app=${BuildConfig.VERSION_NAME} debug=${BuildConfig.DEBUG} " +
            "device=${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
    }

    fun begin(generation: Long, episode: Int, seekMs: Long, prefetch: Boolean, autoNext: Boolean) {
        handler.removeCallbacks(firstFrameWatch)
        attempt = "$generation:$episode"
        startedAt = SystemClock.elapsedRealtime()
        sourceAt = 0
        source = "pending"
        firstFrameAccepted = false
        watchIndex = 0
        record("select", details = "seekMs=$seekMs prefetch=$prefetch autoNext=$autoNext")
        handler.postDelayed(firstFrameWatch, checkpoints[0])
    }

    fun sourceReady(local: Boolean, quality: Int, bytes: Long) {
        source = if (local) "local" else "range"
        sourceAt = SystemClock.elapsedRealtime()
        record("source", details = "quality=$quality bytes=$bytes")
    }

    fun firstFrameDisposition(accepted: Boolean, callbackGeneration: Long) {
        record("first_frame_ui", details = "accepted=$accepted callbackGeneration=$callbackGeneration ${viewState()}")
        if (accepted) {
            firstFrameAccepted = true
            handler.removeCallbacks(firstFrameWatch)
            snapshot("first_frame_visible")
        }
    }

    fun preparationError(error: Exception) {
        record("preparation_error", details = "type=${error.javaClass.name}", error = error)
    }

    fun snapshot(reason: String) {
        record(reason, details = "state=${stateName(player.playbackState)} playing=${player.isPlaying} " +
            "playWhenReady=${player.playWhenReady} suppression=${player.playbackSuppressionReason} " +
            "positionMs=${player.currentPosition} durationMs=${player.duration} bufferedMs=${player.totalBufferedDuration} " +
            "videoSelected=${player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)} " +
            "video={${format(player.videoFormat)}} videoCounters={${counters(player.videoDecoderCounters)}} " +
            "audioCounters={${counters(player.audioDecoderCounters)}} ${viewState()}")
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        record("state", eventTime, "value=${stateName(state)}")
        if (state == Player.STATE_READY || state == Player.STATE_ENDED) snapshot("state_snapshot")
    }

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
        record("playing", eventTime, "value=$isPlaying positionMs=${player.currentPosition}")
    }

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
        record("tracks", eventTime, "groups=${tracks.groups.size} videoSelected=${tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)} " +
            "audioSelected=${tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)}")
        tracks.groups.forEachIndexed { groupIndex, group ->
            for (i in 0 until group.length) {
                record("track", eventTime, "group=$groupIndex index=$i type=${group.type} " +
                    "selected=${group.isTrackSelected(i)} support=${supportName(group.getTrackSupport(i))} ${format(group.getTrackFormat(i))}")
            }
        }
    }

    override fun onVideoEnabled(eventTime: AnalyticsListener.EventTime, counters: DecoderCounters) {
        record("video_enabled", eventTime)
    }

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        record("video_decoder", eventTime, "name=$decoderName initMs=$initializationDurationMs")
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        record("video_format", eventTime, "${format(format)} reuse=${decoderReuseEvaluation?.result} discard=${decoderReuseEvaluation?.discardReasons}")
    }

    override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) {
        record("video_size", eventTime, "size=${videoSize.width}x${videoSize.height} rotation=${videoSize.unappliedRotationDegrees}")
    }

    override fun onSurfaceSizeChanged(eventTime: AnalyticsListener.EventTime, width: Int, height: Int) {
        record("surface_size", eventTime, "size=${width}x$height ${viewState()}")
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        // long: 使用事件自己的媒体身份，迟到的旧集首帧不能误记成当前集解码成功。
        record("first_frame_renderer", eventTime, "renderTimeMs=$renderTimeMs output=${output.javaClass.simpleName} " +
            "outputId=${System.identityHashCode(output)} ${viewState()}")
    }

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
        record("video_dropped", eventTime, "count=$droppedFrames intervalMs=$elapsedMs")
    }

    override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
        record("video_decoder_released", eventTime, "name=$decoderName")
    }

    override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, counters: DecoderCounters) {
        record("video_disabled", eventTime, counters(counters))
    }

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
        record("audio_decoder", eventTime, "name=$decoderName initMs=$initializationDurationMs")
    }

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
        record("audio_format", eventTime, format(format))
    }

    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
        record("audio_advancing", eventTime)
    }

    override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
        // long: 记录平台诊断码和可恢复标记，避免仅凭一次硬解异常就把问题归因于媒体或设备能力。
        val codec = generateSequence<Throwable>(videoCodecError) { it.cause }.take(8)
            .filterIsInstance<android.media.MediaCodec.CodecException>().firstOrNull()
        val details = codec?.let {
            "diagnostic=${it.diagnosticInfo} recoverable=${it.isRecoverable} transient=${it.isTransient}"
        }.orEmpty()
        record("video_codec_error", eventTime, details, videoCodecError)
    }

    override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
        record("audio_codec_error", eventTime, error = audioCodecError)
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
        record("player_error", eventTime, "code=${error.errorCode} name=${error.errorCodeName}", error)
        snapshot("error_snapshot")
    }

    override fun onLoadError(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean) {
        record("load_error", eventTime, "type=${mediaLoadData.dataType} bytes=${loadEventInfo.bytesLoaded} " +
            "loadMs=${loadEventInfo.loadDurationMs} canceled=$wasCanceled", error)
    }

    private fun record(event: String, time: AnalyticsListener.EventTime? = null, details: String = "", error: Throwable? = null) {
        val now = SystemClock.elapsedRealtime()
        val eventMedia = time?.let {
            if (it.windowIndex in 0 until it.timeline.windowCount) it.timeline.getWindow(it.windowIndex, Timeline.Window()).mediaItem.mediaId else "none"
        } ?: "none"
        // long: 每条记录同时携带请求、事件和播放器当前媒体身份，解码器释放事件才不会串到下一集。
        val line = "event=$event attempt=$attempt eventMedia=$eventMedia current=${player.currentMediaItem?.mediaId ?: "none"} " +
            "source=$source elapsedMs=${if (startedAt == 0L) -1 else now - startedAt} " +
            "sourceElapsedMs=${if (sourceAt == 0L) -1 else now - sourceAt} $details"
        if (error == null) Log.i(TAG, line) else Log.e(TAG, line, error)
    }

    override fun close() {
        snapshot("release")
        handler.removeCallbacksAndMessages(null)
        player.removeAnalyticsListener(this)
    }

    private fun format(value: Format?): String = value?.let {
        "mime=${it.sampleMimeType} codecs=${it.codecs} size=${it.width}x${it.height} fps=${it.frameRate} " +
            "bitrate=${it.bitrate} channels=${it.channelCount} sampleRate=${it.sampleRate} " +
            "initBytes=${it.initializationData.sumOf { data -> data.size }} drm=${it.drmInitData != null}"
    } ?: "none"

    private fun counters(value: DecoderCounters?): String {
        value ?: return "none"
        value.ensureUpdated()
        return "input=${value.queuedInputBufferCount} rendered=${value.renderedOutputBufferCount} " +
            "skippedInput=${value.skippedInputBufferCount} skippedOutput=${value.skippedOutputBufferCount} " +
            "dropped=${value.droppedBufferCount} droppedInput=${value.droppedInputBufferCount}"
    }

    private fun stateName(state: Int) = when (state) {
        Player.STATE_IDLE -> "idle"
        Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"
        Player.STATE_ENDED -> "ended"
        else -> state.toString()
    }

    private fun supportName(support: Int) = when (support) {
        C.FORMAT_HANDLED -> "handled"
        C.FORMAT_EXCEEDS_CAPABILITIES -> "exceeds_capabilities"
        C.FORMAT_UNSUPPORTED_DRM -> "unsupported_drm"
        C.FORMAT_UNSUPPORTED_SUBTYPE -> "unsupported_subtype"
        C.FORMAT_UNSUPPORTED_TYPE -> "unsupported_type"
        else -> support.toString()
    }

    companion object { private const val TAG = "PlaybackDiagnostics" }
}
