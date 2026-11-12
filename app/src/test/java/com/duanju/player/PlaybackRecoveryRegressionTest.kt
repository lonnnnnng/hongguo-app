package com.duanju.player

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.media3.common.PlaybackException
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient
import com.duanju.player.core.VideoCache
import com.duanju.player.playback.MediaBackgroundGate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackRecoveryRegressionTest {
    private fun detail(count: Int) = DirectClient.SeriesDetail("1", "fixture", null, count, 0, 0, "", emptyList(), "",
        (1..count).map { DirectClient.SeriesEpisode(it, "v$it", 30, false) })
    private fun player(count: Int = 20) = Robolectric.buildActivity(PlayerActivity::class.java,
        Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java)
            .putExtra("dramaId", "1").putExtra("episodes", count)).apply {
        get().mediaBackgroundGate = MediaBackgroundGate {}
        get().loadSeries = { throw IOException("offline fixture") }
        get().prepareEpisode = { _, _, _, _ -> }
    }
    private fun field(activity: PlayerActivity, name: String, value: Any?) {
        PlayerActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }
    private fun finish(owner: Any) {
        (owner.javaClass.getDeclaredField("executor").apply { isAccessible = true }.get(owner) as ExecutorService)
            .submit {}.get(4, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    @Test fun preparationFailureRestoresGateAndCachedPlayerStillControlsBackgroundPolicy() {
        val values = mutableListOf<Boolean>()
        val host = player()
        host.get().mediaBackgroundGate = MediaBackgroundGate { values += it }
        host.get().prepareEpisode = { _, _, _, _ -> throw IOException("preparation failure") }
        try {
            host.setup(); finish(host.get())
            assertEquals(listOf(false, true), values)
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.playback_error).visibility)
        } finally { host.pause().stop().destroy() }
        assertEquals(true, values.last())
    }
    @Test fun localContainerFailureInvalidatesOnceButUnsupportedFormatKeepsCache() {
        val host = player()
        var preparations = 0
        host.get().prepareEpisode = { _, _, _, _ -> preparations++ }
        try {
            host.setup(); finish(host.get())
            val file = File(VideoCache.dir(host.get()), "1_1.mp4").apply { writeText("broken") }
            fun attach() { field(host.get(), "playingFile", file); field(host.get(), "playingIdentity", VideoCache.identity(file)) }
            attach()
            host.get().handlePlaybackError(PlaybackException("unsupported", null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
            assertTrue(file.exists()); assertEquals(1, preparations)
            attach()
            host.get().handlePlaybackError(PlaybackException("container", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
            finish(host.get())
            assertFalse(file.exists()); assertEquals(2, preparations)
            host.get().handlePlaybackError(PlaybackException("remote", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
            finish(host.get()); assertEquals(2, preparations)
        } finally { host.pause().stop().destroy() }
    }
    @Test fun decoderFailureRepreparesSameEpisodeOnceAtSavedPositionAndKeepsCache() {
        val host = player()
        val requests = java.util.concurrent.CopyOnWriteArrayList<Pair<Int, Long>>()
        host.get().prepareEpisode = { episode, position, _, _ -> requests += episode to position }
        try {
            host.setup(); finish(host.get())
            val file = File(VideoCache.dir(host.get()), "1_1.mp4").apply { writeText("unchanged cache") }
            field(host.get(), "playingFile", file)
            field(host.get(), "playingIdentity", VideoCache.identity(file))
            field(host.get(), "pendingSeekMs", 7109L)
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(host.get()) as androidx.media3.exoplayer.ExoPlayer
            engine.playWhenReady = true
            val error = PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
            host.get().handlePlaybackError(error)
            finish(host.get())
            assertEquals(2, requests.size)
            assertEquals(1 to 7109L, requests.last())
            assertTrue(engine.playWhenReady)
            assertEquals("unchanged cache", file.readText())
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.playback_error).visibility)
            host.get().handlePlaybackError(error)
            finish(host.get())
            assertEquals(2, requests.size)
            assertTrue(file.exists())
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.playback_error).visibility)
        } finally { host.pause().stop().destroy() }
    }
    @Test fun decoderRecoveryPreservesPauseAndDoesNotRestartFromBackground() {
        val host = player()
        var preparations = 0
        host.get().prepareEpisode = { _, _, _, _ -> preparations++ }
        try {
            host.setup(); finish(host.get())
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(host.get()) as androidx.media3.exoplayer.ExoPlayer
            engine.pause()
            host.get().handlePlaybackError(PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
            finish(host.get())
            assertEquals(2, preparations)
            assertFalse(engine.playWhenReady)
            assertEquals(false, PlayerActivity::class.java.getDeclaredField("resumeWhenForeground")
                .apply { isAccessible = true }.get(host.get()))
            PlayerActivity::class.java.getDeclaredMethod("play", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(host.get(), 2, 0L)
            finish(host.get()); assertEquals(3, preparations)
            host.pause()
            host.get().handlePlaybackError(PlaybackException("background decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
            finish(host.get())
            assertEquals(3, preparations)
        } finally { host.stop().destroy() }
    }
    @Test fun catalogRefreshExtendsHistoricalEpisodeLimitWithoutRestartingPlayback() {
        val release = CountDownLatch(1)
        val host = player()
        val requested = java.util.concurrent.CopyOnWriteArrayList<Int>()
        host.get().loadSeries = { release.await(); detail(40) }
        host.get().prepareEpisode = { episode, _, _, _ -> requested += episode }
        try {
            host.setup(); finish(host.get()); assertEquals(listOf(1), requested)
            release.countDown()
            awaitRanking { host.get().findViewById<LinearLayout>(R.id.episode_groups).childCount == 2 }
            PlayerActivity::class.java.getDeclaredMethod("play", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(host.get(), 21, 0L)
            finish(host.get()); assertEquals(listOf(1, 21), requested)
        } finally { release.countDown(); host.pause().stop().destroy() }
    }
    @Test fun validLocalCachePreparesEvenWhenCatalogRefreshFails() {
        val host = Robolectric.buildActivity(PlayerActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java).putExtra("dramaId", "1").putExtra("episodes", 2))
        host.get().mediaBackgroundGate = MediaBackgroundGate {}
        host.get().loadSeries = { throw IOException("offline") }
        val file = File(VideoCache.dir(host.get()), "1_1.mp4")
        file.writeBytes(javaClass.getResourceAsStream("/media/hevc-cache-fixture.mp4")!!.use { it.readBytes() })
        try {
            host.setup(); finish(host.get())
            val playing = PlayerActivity::class.java.getDeclaredField("playingFile").apply { isAccessible = true }.get(host.get())
            assertEquals(file, playing)
            assertTrue(file.exists())
        } finally { host.pause().stop().destroy() }
    }
    @Test fun sparseDetailGridRetainsRealLastEpisodeAndClickTarget() {
        val host = Robolectric.buildActivity(DetailActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java).putExtra("dramaId", "1"))
        host.get().loadDetail = { detail(32).copy(episodes = 31, list = detail(32).list.filter { it.index != 2 }) }
        try {
            host.setup(); finish(host.get())
            val groups = host.get().findViewById<LinearLayout>(R.id.detail_groups)
            groups.getChildAt(1).performClick()
            val list = host.get().findViewById<RecyclerView>(R.id.detail_episodes)
            val adapter = list.adapter as EpisodeNumberAdapter
            assertEquals(32, adapter.indexOf(adapter.itemCount - 1)!!.index)
            val holder = adapter.onCreateViewHolder(list, 0)
            adapter.onBindViewHolder(holder, adapter.itemCount - 1); holder.itemView.performClick()
            val intent = shadowOf(host.get()).nextStartedActivity
            assertEquals(32, intent.getIntExtra("startEpisode", -1)); assertEquals(32, intent.getIntExtra("episodes", -1))
        } finally { host.pause().stop().destroy() }
    }
}
