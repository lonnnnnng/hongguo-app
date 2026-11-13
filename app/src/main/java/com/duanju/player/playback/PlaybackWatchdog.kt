package com.duanju.player.playback

/**
 * long: 播放位置在播放中、前台、已出首帧时超过阈值没有前进，视为卡住。
 * 纯时间计算，便于在单测中固定时钟验证，不依赖播放器。
 */
class PlaybackWatchdog(private val timeoutMs: Long = 20_000L) {
    private var lastPosition = Long.MIN_VALUE
    private var lastProgressAt = Long.MIN_VALUE

    fun reset() {
        lastPosition = Long.MIN_VALUE
        lastProgressAt = Long.MIN_VALUE
    }

    fun stalled(positionMs: Long, playing: Boolean, active: Boolean, nowMs: Long): Boolean {
        if (!active || !playing || positionMs <= 0L) {
            reset()
            return false
        }
        if (positionMs != lastPosition) {
            lastPosition = positionMs
            lastProgressAt = nowMs
            return false
        }
        if (lastProgressAt == Long.MIN_VALUE) lastProgressAt = nowMs
        return nowMs - lastProgressAt >= timeoutMs
    }
}