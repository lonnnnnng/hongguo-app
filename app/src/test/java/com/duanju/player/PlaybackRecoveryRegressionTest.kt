package com.duanju.player

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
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
    private fun detail(count: Int, id: String = "1") = DirectClient.SeriesDetail(id, "fixture", null, count, 0, 0, "", emptyList(), "",
        (1..count).map { DirectClient.SeriesEpisode(it, "v$it", 30, false) })
    private fun player(count: Int = 20) = Robolectric.buildActivity(PlayerActivity::class.java,
        Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java)
            .putExtra("dramaId", "1").putExtra("episodes", count)).apply {
        get().mediaBackgroundGate = MediaBackgroundGate {}
        get().loadSeries = { _, _ -> throw IOException("offline fixture") }
        get().loadSeasons = { _, _, _ -> emptyList() }
        get().loadSeasonDates = { _, _, _ -> }
        get().prepareEpisode = { _, _, _, _ -> }
    }
    private fun season(id: String, count: Int, playable: Boolean = true) =
        com.duanju.player.core.SeriesAggregator.Season(id, "剧$id", "剧", id.toIntOrNull() ?: 1, count, "", playable, null)
    private fun field(activity: PlayerActivity, name: String, value: Any?) {
        PlayerActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }
    private fun finish(owner: Any) {
        (owner.javaClass.getDeclaredField("executor").apply { isAccessible = true }.get(owner) as ExecutorService)
            .submit {}.get(4, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun markPlaying(activity: PlayerActivity) {
        val playback = PlayerActivity::class.java.getDeclaredField("playback").apply { isAccessible = true }
            .get(activity) as PlaybackState
        val generation = PlaybackState::class.java.getDeclaredField("generation").apply { isAccessible = true }
            .getLong(playback)
        assertTrue(playback.ready(playback.selectedEpisode, generation))
    }
    private fun selectedEpisode(activity: PlayerActivity): Int {
        val playback = PlayerActivity::class.java.getDeclaredField("playback").apply { isAccessible = true }.get(activity)
        return PlaybackState::class.java.getDeclaredField("selectedEpisode").apply { isAccessible = true }.getInt(playback)
    }
    private fun awaitRelated(activity: PlayerActivity) {
        val thread = PlayerActivity::class.java.getDeclaredField("relatedThread").apply { isAccessible = true }.get(activity) as Thread?
        thread?.join(4000)
        assertFalse("系列请求应已退出", thread?.isAlive == true)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun awaitSeason(activity: PlayerActivity) {
        val pool = PlayerActivity::class.java.getDeclaredField("seasonExecutor").apply { isAccessible = true }
            .get(activity) as ExecutorService
        pool.submit {}.get(4, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun playEpisode(activity: PlayerActivity, episode: Int) {
        PlayerActivity::class.java.getDeclaredMethod("play", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, episode, 0L)
        finish(activity)
    }
    @Test fun statusShowsRefreshedTotalAndPreloadedEpisodeUntilSwitching() {
        val host = player(20)
        val activity = host.get()
        try {
            host.setup()
            playEpisode(activity, 8)
            val status = activity.findViewById<TextView>(R.id.status)
            assertTrue(status.text.startsWith("第8/20集"))
            field(activity, "prefetchReadyEpisode", 9)
            field(activity, "prefetchQuality", 1080)
            activity.applyCatalog(detail(60))
            val lines = status.text.lines()
            assertTrue(lines.first().startsWith("第8/60集"))
            assertTrue(lines[1].startsWith("第9集已预载 · 1080p"))
            playEpisode(activity, 60)
            assertTrue(status.text.startsWith("第60/60集"))
            assertFalse(status.text.contains("已预载"))
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun singleSeasonHidesRelatedTabOnPlayer() {
        val host = Robolectric.buildActivity(PlayerActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java)
                .putExtra("dramaId", "1").putExtra("title", "归路").putExtra("episodes", 20)).apply {
            get().mediaBackgroundGate = MediaBackgroundGate {}
            get().loadSeries = { _, _ -> detail(20) }
            get().loadSeasons = { _, _, _ -> listOf(com.duanju.player.core.SeriesAggregator.Season("1", "归路", "归路", 1, 20, "", true, null)) }
            get().loadSeasonDates = { _, _, _ -> }
            get().prepareEpisode = { _, _, _, _ -> }
        }
        try {
            host.setup()
            finish(host.get())
            awaitRelated(host.get())
            // long: 接口只回当前季，播放页不显示系列 Tab，选集 Tab 保持可见。
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.tab_related).visibility)
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.tab_episodes).visibility)
        } finally { host.pause().stop().destroy() }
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

    @Test fun delayedMultiSeasonResponseRevealsFirstSeasonPlayerTab() {
        val release = CountDownLatch(1)
        val host = player(2)
        host.get().loadSeries = { _, _ -> detail(2).copy(title = "示例剧第一季", seasonIndex = 1) }
        host.get().loadSeasons = { _, _, _ -> release.await(); listOf(season("1", 2), season("2", 3)) }
        try {
            host.setup(); finish(host.get())
            val tab = host.get().findViewById<View>(R.id.tab_related)
            assertEquals(View.GONE, tab.visibility)
            release.countDown(); awaitRelated(host.get())
            assertTrue(tab.isShown)
            tab.performClick()
            assertEquals(2, host.get().findViewById<RecyclerView>(R.id.related_list).adapter!!.itemCount)
        } finally { release.countDown(); host.pause().stop().destroy() }
    }

    @Test fun delayedSingleSeasonResponseHidesHintedTabAndReturnsToEpisodes() {
        val release = CountDownLatch(1)
        val host = player(2)
        host.get().loadSeries = { _, _ -> detail(2).copy(title = "示例剧第二季", seasonIndex = 2) }
        host.get().loadSeasons = { _, _, _ -> release.await(); listOf(season("1", 2)) }
        try {
            host.setup(); finish(host.get())
            val tab = host.get().findViewById<View>(R.id.tab_related)
            assertTrue(tab.isShown)
            tab.performClick()
            release.countDown(); awaitRelated(host.get())
            assertEquals(View.GONE, tab.visibility)
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.tab_related_indicator).visibility)
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.episode_list).visibility)
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.related_status).visibility)
        } finally { release.countDown(); host.pause().stop().destroy() }
    }

    @Test fun playerSeriesFailureExposesRetryUntilSuccessfulSingleSeasonResponse() {
        val host = player(2)
        host.get().loadSeries = { _, _ -> detail(2) }
        var requests = 0
        host.get().loadSeasons = { _, _, _ ->
            if (++requests <= 2) throw IOException("模拟系列失败")
            listOf(season("1", 2))
        }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get())
            val tab = host.get().findViewById<View>(R.id.tab_related)
            assertTrue(tab.isShown)
            tab.performClick(); awaitRelated(host.get())
            val retry = host.get().findViewById<View>(R.id.related_status)
            assertTrue(retry.isShown)
            assertTrue(retry.isClickable)
            retry.performClick(); awaitRelated(host.get())
            assertEquals(3, requests)
            assertEquals(View.GONE, tab.visibility)
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.tab_related_indicator).visibility)
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.episode_list).visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun userPlayAfterBackgroundRestoresEndOfSeasonContinuation() {
        val host = player(1)
        val requested = java.util.concurrent.CopyOnWriteArrayList<String>()
        host.get().loadSeries = { id, _ -> requested += id; detail(if (id == "2") 3 else 1, id) }
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 1), season("2", 3)) }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get()); markPlaying(host.get())
            host.pause().stop().start().resume()
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(host.get()) as androidx.media3.exoplayer.ExoPlayer
            assertFalse(engine.playWhenReady)
            assertEquals(listOf("1"), requested)
            engine.play()
            shadowOf(Looper.getMainLooper()).idle()
            host.get().onEpisodeEnded(); awaitSeason(host.get()); finish(host.get())
            assertEquals(listOf("1", "2"), requested)
            assertEquals("2", PlayerActivity::class.java.getDeclaredField("dramaId").apply { isAccessible = true }.get(host.get()))
        } finally { host.pause().stop().destroy() }
    }

    @Test fun backgroundPlayRequestCannotAuthorizeSeasonContinuation() {
        val host = player(1)
        host.get().loadSeries = { _, _ -> detail(1) }
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 1), season("2", 3)) }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get()); markPlaying(host.get())
            host.pause().stop()
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(host.get()) as androidx.media3.exoplayer.ExoPlayer
            engine.play()
            shadowOf(Looper.getMainLooper()).idle()
            host.start().resume()
            assertFalse(engine.playWhenReady)
            assertEquals(false, PlayerActivity::class.java.getDeclaredField("resumeWhenForeground").apply { isAccessible = true }.get(host.get()))
        } finally { host.pause().stop().destroy() }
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
            // long: 缓存已作废后再次容器错误，会再自动重新取流一次，之后才落到错误页。
            finish(host.get()); assertEquals(3, preparations)
        } finally { host.pause().stop().destroy() }
    }
    @Test fun cachedEarlyEndInvalidatesSameFileAndRepreparesEpisode() {
        val host = player()
        var preparations = 0
        host.get().prepareEpisode = { _, _, _, _ -> preparations++ }
        try {
            host.setup(); finish(host.get())
            val file = File(VideoCache.dir(host.get()), "1_1.mp4").apply { writeText("truncated but non-empty") }
            field(host.get(), "playingFile", file)
            field(host.get(), "playingIdentity", VideoCache.identity(file))
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(host.get()) as androidx.media3.exoplayer.ExoPlayer
            engine.pause()
            PlayerActivity::class.java.getDeclaredMethod("recoverEarlyCompletion", Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType, Long::class.javaPrimitiveType).apply { isAccessible = true }
                .invoke(host.get(), 1, 1200L, 9000L)
            finish(host.get())
            assertFalse(file.exists())
            assertEquals(2, preparations)
            assertFalse(engine.playWhenReady)
            assertEquals(View.GONE, host.get().findViewById<View>(R.id.playback_error).visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun savedPlayerEpisodeAndPauseIntentOverrideOriginalStartEpisode() {
        val intent = Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java)
            .putExtra("dramaId", "1").putExtra("episodes", 20).putExtra("startEpisode", 1)
        val first = player()
        first.get().prepareEpisode = { _, _, _, _ -> }
        val state = android.os.Bundle()
        try {
            first.setup(); finish(first.get()); playEpisode(first.get(), 7)
            val engine = PlayerActivity::class.java.getDeclaredField("player").apply { isAccessible = true }
                .get(first.get()) as androidx.media3.exoplayer.ExoPlayer
            engine.pause()
            PlayerActivity::class.java.getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java)
                .apply { isAccessible = true }.invoke(first.get(), state)
            val restored = Robolectric.buildActivity(PlayerActivity::class.java, intent)
            restored.get().mediaBackgroundGate = MediaBackgroundGate {}
            restored.get().loadSeries = { _, _ -> throw IOException("offline fixture") }
            restored.get().loadSeasons = { _, _, _ -> emptyList() }
            restored.get().loadSeasonDates = { _, _, _ -> }
            restored.get().prepareEpisode = { _, _, _, _ -> }
            restored.create(state)
            assertEquals(7, selectedEpisode(restored.get()))
            assertFalse(PlayerActivity::class.java.getDeclaredField("resumeWhenForeground").apply { isAccessible = true }
                .get(restored.get()) as Boolean)
            restored.destroy()
        } finally { first.pause().stop().destroy() }
    }

    @Test fun waitingPrefetchDoesNotKeepMediaLeaseAllowedInBackground() {
        val permissions = mutableListOf<Boolean>()
        val host = player()
        host.get().mediaBackgroundGate = MediaBackgroundGate { permissions += it }
        try {
            host.setup(); finish(host.get())
            field(host.get(), "waitingForPrefetch", true)
            field(host.get(), "foreground", false)
            PlayerActivity::class.java.getDeclaredMethod("updateMediaPriority").apply { isAccessible = true }.invoke(host.get())
            assertFalse(permissions.last())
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
        host.get().loadSeries = { _, _ -> release.await(); detail(40) }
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
        host.get().loadSeries = { _, _ -> throw IOException("offline") }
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
        host.get().loadSeasons = { _ -> emptyList() }
        host.get().loadSeasonDates = { _, _, _ -> }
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

    @Test fun lastEpisodeContinuesIntoNextSeasonFirstEpisode() {
        val host = player(2)
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 2), season("2", 3)) }
        host.get().loadSeries = { id, _ -> if (id == "2") detail(3, "2") else detail(2) }
        val prepared = java.util.concurrent.CopyOnWriteArrayList<Int>()
        host.get().prepareEpisode = { episode, _, _, _ -> prepared += episode }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get())
            playEpisode(host.get(), 2)
            markPlaying(host.get())
            host.get().onEpisodeEnded()
            awaitSeason(host.get()); finish(host.get())
            val drama = PlayerActivity::class.java.getDeclaredField("dramaId").apply { isAccessible = true }.get(host.get())
            assertEquals("2", drama)
            assertEquals(3, PlayerActivity::class.java.getDeclaredField("episodes").apply { isAccessible = true }.get(host.get()))
            assertEquals(listOf(1, 2, 1), prepared)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun disabledAutoNextStopsAtSeasonEndWithoutSwitching() {
        val host = player(2)
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 2), season("2", 3)) }
        host.get().loadSeries = { _, _ -> detail(2) }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get())
            host.get().findViewById<Switch>(R.id.auto_next).isChecked = false
            playEpisode(host.get(), 2)
            markPlaying(host.get())
            host.get().onEpisodeEnded()
            awaitSeason(host.get())
            assertEquals("1", PlayerActivity::class.java.getDeclaredField("dramaId").apply { isAccessible = true }.get(host.get()))
            assertTrue(host.get().findViewById<TextView>(R.id.status).text.toString().contains("已暂停自动连播"))
        } finally { host.pause().stop().destroy() }
    }

    @Test fun failedNextSeasonLoadKeepsCurrentSeasonAndReportsFailure() {
        val host = player(2)
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 2), season("2", 3)) }
        host.get().loadSeries = { id, _ -> if (id == "2") throw IOException("synthetic failure") else detail(2) }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get())
            playEpisode(host.get(), 2)
            markPlaying(host.get())
            host.get().onEpisodeEnded()
            awaitSeason(host.get()); finish(host.get())
            assertEquals("1", PlayerActivity::class.java.getDeclaredField("dramaId").apply { isAccessible = true }.get(host.get()))
            assertTrue(host.get().findViewById<TextView>(R.id.status).text.toString().contains("切换失败"))
        } finally { host.pause().stop().destroy() }
    }

    @Test fun pausingCancelsInFlightSeasonSwitch() {
        val release = CountDownLatch(1)
        val host = player(2)
        host.get().loadSeasons = { _, _, _ -> listOf(season("1", 2), season("2", 3)) }
        host.get().loadSeries = { id, _ -> if (id == "2") { release.await(); detail(3, "2") } else detail(2) }
        try {
            host.setup(); finish(host.get()); awaitRelated(host.get())
            playEpisode(host.get(), 2)
            markPlaying(host.get())
            host.get().onEpisodeEnded()
            host.pause()
            release.countDown()
            awaitSeason(host.get()); finish(host.get())
            assertEquals("1", PlayerActivity::class.java.getDeclaredField("dramaId").apply { isAccessible = true }.get(host.get()))
        } finally { release.countDown(); host.stop().destroy() }
    }
}
