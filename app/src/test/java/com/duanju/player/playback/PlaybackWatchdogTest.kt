package com.duanju.player.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackWatchdogTest {
    private fun watchdog() = PlaybackWatchdog(timeoutMs = 20_000L)

    @Test fun reportsStallOnlyWhenPositionStopsAdvancing() {
        val watchdog = watchdog()
        assertFalse(watchdog.stalled(1_000L, playing = true, active = true, nowMs = 0L))
        assertFalse(watchdog.stalled(1_000L, playing = true, active = true, nowMs = 10_000L))
        assertTrue(watchdog.stalled(1_000L, playing = true, active = true, nowMs = 20_000L))
        assertFalse(watchdog.stalled(2_000L, playing = true, active = true, nowMs = 21_000L))
        assertFalse(watchdog.stalled(2_000L, playing = true, active = true, nowMs = 30_000L))
    }

    @Test fun pausesInactiveOrBackgroundPlaybackBeforeFirstFrame() {
        val watchdog = watchdog()
        assertFalse(watchdog.stalled(5_000L, playing = false, active = true, nowMs = 0L))
        assertFalse(watchdog.stalled(5_000L, playing = true, active = false, nowMs = 10_000L))
        assertFalse(watchdog.stalled(0L, playing = true, active = true, nowMs = 20_000L))
        // 恢复播放后从新的时间点重新计时
        assertFalse(watchdog.stalled(5_000L, playing = true, active = true, nowMs = 40_000L))
        assertTrue(watchdog.stalled(5_000L, playing = true, active = true, nowMs = 60_000L))
    }
}