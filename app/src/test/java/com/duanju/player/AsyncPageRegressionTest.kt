package com.duanju.player

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.SearchEntry
import com.duanju.player.core.nativeapi.SearchPage
import com.duanju.player.core.DirectClient
import com.duanju.player.core.SeriesAggregator
import com.duanju.player.core.VideoCache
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class AsyncPageRegressionTest {
    @Test fun detailStartsIndependentCacheServiceAndReleasesOnlyItsObserverOnExit() {
        val id = "detail-service-fixture"
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra("dramaId", id).putExtra("title", "缓存测试")
        val controller = Robolectric.buildActivity(DetailActivity::class.java, intent)
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail(id, "缓存测试", null, 1, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "v1", 60, false))) }
        activity.loadSeasons = { emptyList() }
        activity.loadSeasonDates = { _, _, _ -> }
        controller.setup()
        finishQueuedWork(activity)
        activity.findViewById<View>(R.id.detail_cache_all).performClick()
        val service = shadowOf(RuntimeEnvironment.getApplication() as android.app.Application).nextStartedService
        assertEquals(com.duanju.player.playback.EpisodeCacheService::class.java.name, service.component!!.className)
        assertEquals(id, service.getStringExtra("dramaId"))
        controller.pause().stop().destroy()
        assertNull(shadowOf(RuntimeEnvironment.getApplication() as android.app.Application).nextStoppedService)
    }

    @Test fun detailsOpenExistingPausedTasksInsteadOfRestartingAfterProcessRecovery() {
        val id="paused-detail"
        val app=RuntimeEnvironment.getApplication()
        val data=DirectClient.SeriesDetail(id,"暂停测试",null,1,0,1,"",emptyList(),"",listOf(DirectClient.SeriesEpisode(1,"v1",60,false)))
        val store=com.duanju.player.cache.CacheStore.get(app)
        store.accept(data);store.pause(id);store.recover()
        val controller=Robolectric.buildActivity(DetailActivity::class.java,Intent(app,DetailActivity::class.java).putExtra("dramaId",id))
        val activity=controller.get()
        activity.loadDetail={data};activity.loadSeasons={emptyList()};activity.loadSeasonDates={_,_,_->}
        try {
            controller.setup();finishQueuedWork(activity)
            activity.findViewById<View>(R.id.detail_cache_all).performClick()
            assertEquals(CacheActivity::class.java.name,shadowOf(activity).nextStartedActivity.component!!.className)
            assertNull(shadowOf(activity).nextStartedService)
            assertEquals(com.duanju.player.cache.CacheState.PAUSED,store.episodes(id).single().state)
        } finally {controller.pause().stop().destroy()}
    }

    @Test fun historyDetailsResumeSavedEpisodeOnlyAfterExplicitPlay() {
        val id = "history-detail"
        val app = RuntimeEnvironment.getApplication()
        HistoryStore.upsert(app, HistoryEntry(id, "续播测试", 3, 2, 12000, 1))
        val controller = Robolectric.buildActivity(DetailActivity::class.java,
            Intent(app, DetailActivity::class.java).putExtra("dramaId", id).putExtra("fromHistory", true))
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail(id, "续播测试", null, 3, 0, 1, "", emptyList(), "",
            (1..3).map { DirectClient.SeriesEpisode(it, "v$it", 60, false) }) }
        activity.loadSeasons = { emptyList() }
        activity.loadSeasonDates = { _, _, _ -> }
        try {
            controller.setup(); finishQueuedWork(activity)
            assertNull(shadowOf(activity).nextStartedActivity)
            val button = activity.findViewById<android.widget.Button>(R.id.detail_play)
            assertEquals("继续第 2 集", button.text.toString())
            button.performClick()
            val launch = shadowOf(activity).nextStartedActivity
            assertEquals(PlayerActivity::class.java.name, launch.component!!.className)
            assertEquals(0, launch.getIntExtra("startEpisode", -1))
            assertEquals(12000L, HistoryStore.find(activity, id)?.positionMs)
        } finally { controller.pause().stop().destroy(); HistoryStore.remove(app, id) }
    }

    @Test fun recreationRestoresSubmittedQueryAndResultsInsteadOfHistory() {
        val original = Robolectric.buildActivity(SearchActivity::class.java).setup()
        val saved = android.os.Bundle()
        try {
            val activity = original.get()
            activity.searchPage = { _, _, _ -> SearchPage(listOf(SearchEntry(drama("first")))) }
            activity.findViewById<EditText>(R.id.search_input).setText("示例")
            activity.findViewById<View>(R.id.search_go).performClick()
            finishQueuedWork(activity)
            original.saveInstanceState(saved)
        } finally { original.pause().stop().destroy() }
        val restored = Robolectric.buildActivity(SearchActivity::class.java)
        val queries = mutableListOf<String>()
        restored.get().searchPage = { keyword, _, _ -> queries.add(keyword); SearchPage(listOf(SearchEntry(drama("restored")))) }
        try {
            restored.create(saved).start().restoreInstanceState(saved).resume().visible()
            val activity = restored.get()
            finishQueuedWork(activity)
            assertEquals(listOf("示例"), queries)
            assertEquals("示例", activity.findViewById<EditText>(R.id.search_input).text.toString())
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.search_list).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_suggest).visibility)
        } finally { restored.pause().stop().destroy() }
    }

    @Test fun failedSearchCanRetrySameKeywordAndClearingRestoresInputFocus() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        val activity = controller.get()
        var requests = 0
        activity.searchPage = { _, _, _ ->
            if (++requests == 1) throw java.io.IOException("模拟网络失败")
            SearchPage(listOf(SearchEntry(drama("recovered"))))
        }
        try {
            val input = activity.findViewById<EditText>(R.id.search_input)
            input.setText("示例")
            activity.findViewById<View>(R.id.search_go).performClick()
            finishQueuedWork(activity)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.search_retry).visibility)
            activity.findViewById<View>(R.id.search_retry).performClick()
            finishQueuedWork(activity)
            assertEquals(2, requests)
            assertEquals(1, activity.findViewById<RecyclerView>(R.id.search_list).adapter!!.itemCount)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_retry).visibility)
            activity.findViewById<View>(R.id.search_clear).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(input.hasFocus())
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.search_suggest).visibility)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun relatedFailureKeepsRetryInsteadOfCachingEmpty() {
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra("dramaId", "series").putExtra("title", "示例剧")
        val controller = Robolectric.buildActivity(DetailActivity::class.java, intent)
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail("series", "示例剧", null, 1, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "vid", 60, false))) }
        activity.loadSeasonDates = { _, _, _ -> }
        var requests = 0
        activity.loadSeasons = { _ ->
            if (++requests == 1) throw java.io.IOException("模拟关联失败")
            listOf(
                SeriesAggregator.Season("series", "示例剧", "示例剧", 1, 1, "短剧", true, null, onlineDate = "2025-03-04"),
                SeriesAggregator.Season("second", "示例剧第二季", "示例剧", 2, 2, "短剧", true, null, onlineDate = "2026-12-01")
            )
        }
        fun awaitRelated() {
            val thread = DetailActivity::class.java.getDeclaredField("relatedThread").apply { isAccessible = true }.get(activity) as Thread
            thread.join(2000)
            assertFalse(thread.isAlive)
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            controller.setup()
            finishQueuedWork(activity)
            // long: 系列在详情加载完成后自动请求，无需先点开“系列”页。
            awaitRelated()
            val status = activity.findViewById<android.widget.TextView>(R.id.detail_related_status)
            // long: 系列只在“系列”页展示，未切到该页时失败提示不抢占选集列表。
            assertEquals(View.GONE, status.visibility)
            val tab = activity.findViewById<View>(R.id.detail_tab_related)
            // long: 隐藏控件也能被 performClick 调用，必须先验证真实用户能看到入口。
            assertTrue(tab.isShown)
            tab.performClick()
            awaitRelated()
            assertEquals(2, requests)
            assertEquals(View.GONE, status.visibility)
            val related = activity.findViewById<RecyclerView>(R.id.detail_related)
            assertEquals(View.VISIBLE, related.visibility)
            assertEquals(2, related.adapter!!.itemCount)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun relatedRetryConfirmingSingleSeasonReturnsToEpisodesAndHidesIndicator() {
        val controller = Robolectric.buildActivity(DetailActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java).putExtra("dramaId", "1"))
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail("1", "示例剧第一季", null, 1, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "vid", 60, false))) }
        activity.loadSeasonDates = { _, _, _ -> }
        var requests = 0
        activity.loadSeasons = { _ ->
            if (++requests <= 2) throw java.io.IOException("模拟关联失败")
            listOf(SeriesAggregator.Season("1", "示例剧第一季", "示例剧", 1, 1, "", true))
        }
        try {
            controller.setup(); finishQueuedWork(activity); awaitRelated(activity)
            val tab = activity.findViewById<View>(R.id.detail_tab_related)
            assertTrue(tab.isShown)
            tab.performClick(); awaitRelated(activity)
            val retry = activity.findViewById<View>(R.id.detail_related_status)
            assertTrue(retry.isShown)
            assertTrue(retry.isClickable)
            retry.performClick(); awaitRelated(activity)
            assertEquals(3, requests)
            assertEquals(View.GONE, tab.visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.detail_tab_related_indicator).visibility)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.detail_episodes).visibility)
            assertEquals(View.GONE, retry.visibility)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun singleSeasonKeepsRelatedTabHidden() {
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra("dramaId", "road").putExtra("title", "归路")
        val controller = Robolectric.buildActivity(DetailActivity::class.java, intent)
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail("road", "归路", null, 78, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "vid", 60, false))) }
        activity.loadSeasonDates = { _, _, _ -> }
        activity.loadSeasons = { _ ->
            listOf(SeriesAggregator.Season("road", "归路", "归路", 1, 78, "短剧", true, null))
        }
        try {
            controller.setup()
            finishQueuedWork(activity)
            awaitRelated(activity)
            // long: 接口只回当前季且标题无季号，说明不是系列剧，系列 Tab 必须隐藏。
            assertEquals(View.GONE, activity.findViewById<View>(R.id.detail_tab_related).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.detail_tab_related_indicator).visibility)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.detail_tab_episodes).visibility)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun multiSeasonKeepsRelatedTabVisible() {
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra("dramaId", "series").putExtra("title", "示例剧第一季")
        val controller = Robolectric.buildActivity(DetailActivity::class.java, intent)
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail("series", "示例剧第一季", null, 1, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "vid", 60, false))) }
        activity.loadSeasonDates = { _, _, _ -> }
        activity.loadSeasons = { _ ->
            listOf(SeriesAggregator.Season("series", "示例剧第一季", "示例剧", 1, 1, "短剧", true, null),
                SeriesAggregator.Season("second", "示例剧第二季", "示例剧", 2, 2, "短剧", true, null))
        }
        try {
            controller.setup()
            finishQueuedWork(activity)
            awaitRelated(activity)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.detail_tab_related).visibility)
            activity.findViewById<View>(R.id.detail_tab_related).performClick()
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.detail_related).adapter!!.itemCount)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun emptyCoverClearsImageWhenRelatedHolderIsReused() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        try {
            val activity = controller.get()
            val adapter = RelatedAdapter("series") {}
            adapter.submit(listOf(SeriesAggregator.Season("second", "第二季", "示例剧", 2, 1, "短剧", true, null)))
            val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
            holder.cover.setImageDrawable(ColorDrawable(Color.RED))
            adapter.onBindViewHolder(holder, 0)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(holder.cover.drawable)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun blankCoverAlsoClearsExistingImage() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        try {
            val image = ImageView(controller.get())
            image.setImageDrawable(ColorDrawable(Color.RED))
            BitmapLoader.load("  ", image)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(image.drawable)
        } finally { controller.pause().stop().destroy() }
    }

    @Test
    fun clearingInputWhileOldSearchFinishesKeepsHistoryVisible() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        val activity = controller.get()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        activity.searchPage = { _, _, _ ->
            started.countDown()
            // long: 故意模拟不响应取消的旧服务器，验证界面仍会拒绝迟到结果。
            waitIgnoringInterrupt(release)
            SearchPage(listOf(SearchEntry(drama("old"))))
        }
        try {
            activity.findViewById<EditText>(R.id.search_input).setText("A")
            activity.findViewById<View>(R.id.search_go).performClick()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            activity.findViewById<View>(R.id.search_clear).performClick()
            release.countDown()
            finishQueuedWork(activity)
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.search_suggest).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_list).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_loading).visibility)
            assertEquals(0, activity.findViewById<RecyclerView>(R.id.search_list).adapter!!.itemCount)
        } finally { release.countDown(); controller.pause().stop().destroy() }
    }

    @Test
    fun replacingKeywordDoesNotDropNewSearchOrDisplayOldResults() {
        val controller = Robolectric.buildActivity(SearchActivity::class.java).setup()
        val activity = controller.get()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        activity.searchPage = { keyword, _, _ ->
            queries.add(keyword)
            if (keyword == "A") { started.countDown(); waitIgnoringInterrupt(release) }
            if (keyword == "A") SearchPage(listOf(SearchEntry(drama("old")))) else SearchPage(emptyList())
        }
        try {
            val input = activity.findViewById<EditText>(R.id.search_input)
            input.setText("A")
            activity.findViewById<View>(R.id.search_go).performClick()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            input.setText("B")
            activity.findViewById<View>(R.id.search_go).performClick()
            release.countDown()
            finishQueuedWork(activity)
            assertEquals(listOf("A", "B"), queries)
            assertEquals("B", input.text.toString())
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.search_empty).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_list).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.search_loading).visibility)
            assertEquals(0, activity.findViewById<RecyclerView>(R.id.search_list).adapter!!.itemCount)
        } finally { release.countDown(); controller.pause().stop().destroy() }
    }

    @Test
    fun relatedResponseCannotReopenTabAfterUserReturnedToEpisodes() {
        val intent = Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java)
            .putExtra("dramaId", "series").putExtra("title", "示例剧")
        val controller = Robolectric.buildActivity(DetailActivity::class.java, intent)
        val activity = controller.get()
        activity.loadDetail = { DirectClient.SeriesDetail(
            "series", "示例剧", null, 1, 0, 1, "", emptyList(), "",
            listOf(DirectClient.SeriesEpisode(1, "vid", 60, false))
        ) }
        activity.loadSeasonDates = { _, _, _ -> }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        activity.loadSeasons = { _ ->
            started.countDown()
            waitIgnoringInterrupt(release)
            listOf(SeriesAggregator.Season("series", "示例剧", "示例剧", 1, 1, "短剧", true, null),
                SeriesAggregator.Season("second", "示例剧第二季", "示例剧", 2, 2, "短剧", true, null))
        }
        fun awaitRelated() {
            val thread = DetailActivity::class.java.getDeclaredField("relatedThread").apply { isAccessible = true }.get(activity) as Thread
            thread.join(2000)
            assertFalse(thread.isAlive)
            shadowOf(Looper.getMainLooper()).idle()
        }
        try {
            controller.setup()
            finishQueuedWork(activity)
            assertTrue(started.await(2, TimeUnit.SECONDS))
            activity.findViewById<View>(R.id.detail_tab_related).performClick()
            activity.findViewById<View>(R.id.detail_tab_episodes).performClick()
            release.countDown()
            awaitRelated()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.detail_episodes).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.detail_related).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.detail_related_status).visibility)
            activity.findViewById<View>(R.id.detail_tab_related).performClick()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.detail_related).visibility)
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.detail_related).adapter!!.itemCount)
        } finally { release.countDown(); controller.pause().stop().destroy() }
    }

    @Test
    fun footerVisibilityChangesProduceStructuralAdapterNotifications() {
        val adapter = HomeAdapter {}
        adapter.submit(listOf(drama("one")))
        val events = mutableListOf<String>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { events.add("insert:$positionStart:$itemCount") }
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { events.add("remove:$positionStart:$itemCount") }
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) { events.add("change:$positionStart:$itemCount") }
        })
        adapter.setFooter(true)
        assertEquals(2, adapter.itemCount)
        adapter.setFooter(true)
        assertEquals(2, adapter.itemCount)
        adapter.setFooter(false)
        assertEquals(1, adapter.itemCount)
        assertEquals(listOf("insert:1:1", "remove:1:1"), events)
    }

    private fun awaitRelated(activity: DetailActivity) {
        (DetailActivity::class.java.getDeclaredField("relatedThread").apply { isAccessible = true }.get(activity) as Thread?)
            ?.join(2000)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun finishQueuedWork(activity: Any) {
        val executor = activity.javaClass.getDeclaredField("executor").apply { isAccessible = true }.get(activity) as ExecutorService
        executor.submit {}.get(3, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitIgnoringInterrupt(latch: CountDownLatch) {
        while (true) {
            try { check(latch.await(3, TimeUnit.SECONDS)); return } catch (_: InterruptedException) { }
        }
    }

    private fun drama(id: String) = DirectClient.HomeDrama(
        id, id, 1, null, "", 0, null, null, "", 0, "", "", 0
    )
}
