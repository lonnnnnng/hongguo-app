package com.duanju.player

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.media3.exoplayer.ExoPlayer
import com.duanju.player.core.DirectClient
import com.duanju.player.core.nativeapi.*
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class TvRegressionTest {
    private fun detail() = DirectClient.SeriesDetail("1", "电视示例", null, 2, 0, 1, "简介", emptyList(), "",
        listOf(DirectClient.SeriesEpisode(1, "v1", 30, false), DirectClient.SeriesEpisode(2, "v2", 30, false)))
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    private fun finish(owner: Any) {
        (field(owner, "executor") as ExecutorService).submit {}.get(4, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun click(activity: TvActivity, text: String) {
        val view = views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }
        assertTrue(view.isShown)
        view.performClick()
    }
    private fun television() = Robolectric.buildActivity(TvActivity::class.java).apply {
        get().rankingLoader = { _, _, _ -> RankingPage(listOf(RankingEntry("video:1", "电视示例", null, 1, "", "", "", "1", 2)), emptyList(), null) }
        get().detailLoader = { _, _ -> detail() }
        get().seasonsLoader = { _, _ -> emptyList() }
    }
    private fun player(tv: Boolean) = Robolectric.buildActivity(PlayerActivity::class.java,
        Intent(RuntimeEnvironment.getApplication(), PlayerActivity::class.java)
            .putExtra("dramaId", "1").putExtra("episodes", 2).putExtra(TvMode.EXTRA, tv)).apply {
        get().mediaBackgroundGate = MediaBackgroundGate {}
        get().loadSeries = { _, _ -> detail() }
        get().loadSeasons = { _, _, _ -> emptyList() }
        get().loadSeasonDates = { _, _, _ -> }
        get().prepareEpisode = { _, _, _, _ -> }
    }
    private fun key(activity: PlayerActivity, code: Int) {
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun tvDetailsFocusResumeAndLaunchSharedPlayerInTelevisionMode() {
        val host = television()
        try {
            host.setup(); finish(host.get())
            TvActivity::class.java.getDeclaredMethod("showDetail", String::class.java).apply { isAccessible = true }.invoke(host.get(), "1")
            finish(host.get())
            val focused = (field(host.get(), "root") as View).findFocus() as? TextView
            assertEquals("继续观看", focused?.text?.toString())
            click(host.get(), "从第1集播放")
            val intent = shadowOf(host.get()).nextStartedActivity
            assertEquals(PlayerActivity::class.java.name, intent.component!!.className)
            assertTrue(intent.getBooleanExtra(TvMode.EXTRA, false))
            assertEquals(1, intent.getIntExtra("startEpisode", 0))
        } finally { host.pause().stop().destroy() }
    }

    @Test fun tvFailureHasVisibleFocusedRetryAndRecoversWithoutDuplicateControls() {
        val host = television()
        var requests = 0
        host.get().rankingLoader = { _, _, _ ->
            if (++requests == 1) throw java.io.IOException("offline")
            RankingPage(emptyList(), emptyList(), null)
        }
        try {
            host.setup(); finish(host.get())
            val focused = (field(host.get(), "root") as View).findFocus() as? TextView
            assertEquals("重试", focused?.text?.toString())
            click(host.get(), "重试"); finish(host.get())
            assertEquals(2, requests)
            assertFalse(views(host.get().window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "重试" })
        } finally { host.pause().stop().destroy() }
    }

    @Test fun editingTvSearchRejectsLateResponseBeforeSubmittingNewWord() {
        val host = television()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        host.get().searchLoader = { _, _, _ ->
            started.countDown()
            while (release.count > 0) { try { release.await() } catch (_: InterruptedException) { } }
            SearchPage(listOf(SearchEntry(DirectClient.HomeDrama("1", "旧结果", 2, null, "", 0, null, null, "", 1, "", "", 1))))
        }
        try {
            host.setup(); finish(host.get()); click(host.get(), "搜索")
            val input = views(host.get().window.decorView).filterIsInstance<EditText>().single()
            input.setText("旧词")
            input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
            assertTrue(started.await(3, TimeUnit.SECONDS))
            input.setText("新词"); release.countDown(); finish(host.get())
            assertFalse(views(host.get().window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "旧结果" })
        } finally { release.countDown(); host.pause().stop().destroy() }
    }

    @Test fun televisionPlayerUsesLandscapeAndRemoteFirstControls() {
        val host = player(true)
        try {
            host.setup(); finish(host.get())
            val activity = host.get()
            val engine = field(activity, "player") as ExoPlayer
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, activity.requestedOrientation)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.episode_panel).visibility)
            engine.pause()
            key(activity, KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(engine.playWhenReady)
            activity.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 1))
            assertTrue(engine.playWhenReady)
            key(activity, KeyEvent.KEYCODE_DPAD_CENTER)
            assertFalse(engine.playWhenReady)
            key(activity, KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.episode_panel).visibility)
            assertTrue(activity.findViewById<View>(R.id.tab_episodes).hasFocus())
            activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(activity.isFinishing)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.episode_panel).visibility)
            key(activity, KeyEvent.KEYCODE_MENU)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.episode_panel).visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun phonePlayerKeepsPortraitLayoutAndEpisodePanel() {
        val host = player(false)
        try {
            host.setup(); finish(host.get())
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.player_top_bar).visibility)
            assertEquals(View.VISIBLE, host.get().findViewById<View>(R.id.episode_panel).visibility)
            assertFalse(field(host.get(), "television") as Boolean)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun televisionSettingsDoNotOfferPhoneInterfaceSwitch() {
        val host = television()
        try {
            host.setup(); finish(host.get()); click(host.get(), "设置")
            val labels = views(host.get().window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(labels.any { it.startsWith("自动连播") })
            assertTrue(labels.contains("失败自动重试次数：3 次"))
            click(host.get(),"失败自动重试次数：3 次")
            org.robolectric.shadows.ShadowDialog.getLatestDialog().findViewById<android.widget.LinearLayout>(R.id.app_dialog_choices).getChildAt(1).performClick()
            assertEquals(1,AppSettings.cacheRetryCount(host.get()))
            assertTrue(views(host.get().window.decorView).filterIsInstance<TextView>().any {it.text.toString()=="失败自动重试次数：1 次"})
            assertFalse(labels.any { it.contains("手机界面") || it.contains("电视 / 投影仪界面") })
        } finally { host.pause().stop().destroy() }
    }

    @Test fun televisionHistoryOpensDetailsBeforeStartingPlayback() {
        val host = television()
        try {
            HistoryStore.upsert(host.get(), HistoryEntry("1", "电视示例", 2, 2, 15000, 1))
            host.setup(); finish(host.get()); click(host.get(), "观看历史")
            val list = views(host.get().window.decorView).filterIsInstance<androidx.recyclerview.widget.RecyclerView>().first()
            @Suppress("UNCHECKED_CAST")
            val adapter = list.adapter as androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>
            val holder = adapter.onCreateViewHolder(list, 0)
            adapter.onBindViewHolder(holder, 0)
            holder.itemView.performClick(); finish(host.get())
            assertEquals("detail", field(host.get(), "screen"))
            assertNull(shadowOf(host.get()).nextStartedActivity)
            click(host.get(), "继续观看")
            assertEquals(PlayerActivity::class.java.name, shadowOf(host.get()).nextStartedActivity.component!!.className)
        } finally { HistoryStore.remove(host.get(), "1"); host.pause().stop().destroy() }
    }

    @Test fun emptyHistoryFeedbackRemainsVisible() {
        val host = television()
        try {
            host.setup(); finish(host.get()); click(host.get(), "观看历史")
            val status = field(host.get(), "status") as TextView
            assertEquals("暂无观看记录", status.text.toString())
            assertEquals(View.VISIBLE, status.visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun returningFromSecondPageDetailKeepsCardsAndAvoidsReload() {
        val host = television()
        var requests = 0
        host.get().rankingLoader = { selection, cursor, _ ->
            requests++
            if (cursor == null) RankingPage(
                listOf(RankingEntry("first", "第一部", null, 1, "", "", "", "1", 2)), emptyList(),
                RankingCursor(selection, 10, "session", "version", "", listOf("first")))
            else RankingPage(listOf(RankingEntry("second", "第二部", null, 2, "", "", "", "2", 2)), emptyList(), null)
        }
        fun property(target: Any, name: String): Any? = target.javaClass.getDeclaredField(name)
            .apply { isAccessible = true }.get(target)
        try {
            host.setup(); finish(host.get())
            val rows = property(field(host.get(), "cards")!!, "rows") as List<*>
            property(rows.single { property(it!!, "title") == "加载更多" }!!, "click")!!.let { (it as Function0<*>).invoke() }
            finish(host.get())
            val latestRows = property(field(host.get(), "cards")!!, "rows") as List<*>
            property(latestRows.single { property(it!!, "key") == "second" }!!, "click")!!.let { (it as Function0<*>).invoke() }
            finish(host.get())
            host.get().onBackPressedDispatcher.onBackPressed()
            assertEquals("ranking", field(host.get(), "screen"))
            assertEquals(2, requests)
            assertEquals(listOf("first", "second"),
                ((property(field(host.get(), "cards")!!, "rows") as List<*>).map { property(it!!, "key") }))
        } finally { host.pause().stop().destroy() }
    }

    @Test fun televisionRankingShowsOneRefreshActionAndNoRedundantRankingButton() {
        val host = television()
        try {
            host.setup(); finish(host.get())
            val all = views(host.get().window.decorView)
            assertTrue(all.filterIsInstance<TextView>().any { it.text.toString() == "首页" })
            assertFalse(all.filterIsInstance<TextView>().any { it.text.toString() == "排行榜" })
            val refresh = all.firstOrNull { it.contentDescription == "刷新当前榜单" }
            assertNotNull(refresh)
            assertTrue(refresh!!.isShown)
            assertTrue(refresh.isFocusable)
        } finally { host.pause().stop().destroy() }
    }

    @Test @Config(qualifiers = "land-television")
    fun televisionDeviceRoutesMobileLauncherToTelevisionWithoutOverride() {
        val host = Robolectric.buildActivity(MainActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), MainActivity::class.java).putExtra("phone", true))
        try {
            host.setup()
            assertTrue(TvMode.isTelevision(host.get()))
            assertEquals(TvActivity::class.java.name, shadowOf(host.get()).nextStartedActivity.component!!.className)
            assertTrue(host.get().isFinishing)
        } finally { host.pause().stop().destroy() }
    }
}
