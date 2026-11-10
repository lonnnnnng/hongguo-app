package com.duanju.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h780dp-port")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchPaginationRegressionTest {
    private fun entry(id: String) = SearchEntry(DirectClient.HomeDrama(id, "示例剧$id", 38, null,
        "8.1", 7193676, "爆剧", null, "穿越古代后以现代知识改变命运，在一次次危机中守护家人，展开全新旅程。",
        1004, "4760万热度", "脑洞 · 穿越 · 古代", 0), "更新到第38集", "165.3万收藏")
    private fun cursor(offset: Int = 6, word: String = "词") = SearchCursor(word, offset, "session-$word", offset.toString())
    private fun finish(activity: SearchActivity) {
        val executor = SearchActivity::class.java.getDeclaredField("executor").apply { isAccessible = true }.get(activity) as ExecutorService
        executor.submit {}.get(3, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun start(activity: SearchActivity, word: String = "词") {
        activity.findViewById<EditText>(R.id.search_input).setText(word)
        activity.findViewById<View>(R.id.search_go).performClick()
        finish(activity)
    }
    private fun host(loader: (String, SearchCursor?, TaskCancellation) -> SearchPage, test: (SearchActivity) -> Unit) {
        val host = Robolectric.buildActivity(SearchActivity::class.java)
        host.get().searchPage = loader
        try { host.setup(); test(host.get()) } finally { host.pause().stop().destroy() }
    }

    @Test fun paginationFailurePreservesResultsAndRetriesSameCursorWithoutDuplicateCards() {
        val requests = mutableListOf<SearchCursor?>()
        host({ _, next, _ ->
            requests += next
            if (requests.size == 2) throw java.io.IOException("offline")
            if (next == null) SearchPage(listOf(entry("1")), cursor())
            else SearchPage(listOf(entry("1"), entry("2"), entry("2")))
        }) { activity ->
            start(activity)
            val list = activity.findViewById<RecyclerView>(R.id.search_list)
            activity.loadMore(); finish(activity)
            assertEquals(1, list.adapter!!.itemCount)
            assertEquals(View.VISIBLE, list.visibility)
            val feedback = activity.findViewById<TextView>(R.id.search_feedback)
            assertEquals("加载失败，点击重试", feedback.text.toString())
            feedback.performClick(); finish(activity)
            assertSame(requests[1], requests[2])
            assertEquals(2, list.adapter!!.itemCount)
            assertEquals("已显示全部结果", feedback.text.toString())
            activity.loadMore(); finish(activity)
            assertEquals(3, requests.size)
        }
    }

    @Test fun filteredOrDuplicatePageRequiresManualContinueAndCanReachLaterResults() {
        val requests = mutableListOf<Int>()
        host({ _, next, _ ->
            requests += next?.offset ?: 0
            when (next?.offset) {
                null -> SearchPage(emptyList(), cursor())
                6 -> SearchPage(listOf(entry("1")), cursor(26))
                26 -> SearchPage(listOf(entry("1")), cursor(46))
                else -> SearchPage(listOf(entry("2")))
            }
        }) { activity ->
            start(activity)
            val feedback = activity.findViewById<TextView>(R.id.search_feedback)
            assertTrue(feedback.isClickable)
            assertEquals(1, requests.size)
            feedback.performClick(); finish(activity)
            activity.loadMore(); finish(activity)
            assertEquals("本页没有新增短剧，点击继续加载", feedback.text.toString())
            feedback.performClick(); finish(activity)
            assertEquals(listOf(0, 6, 26, 46), requests)
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.search_list).adapter!!.itemCount)
        }
    }

    @Test fun stalePaginationResponseCannotReplaceAnotherKeywordsResults() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = mutableListOf<Pair<String, SearchCursor?>>()
        host({ word, next, _ ->
            requests += word to next
            if (next != null) {
                started.countDown()
                while (true) try { check(release.await(3, TimeUnit.SECONDS)); break } catch (_: InterruptedException) { }
                SearchPage(listOf(entry("old")))
            } else SearchPage(listOf(entry(word)), cursor(word = word))
        }) { activity ->
            try {
                start(activity)
                activity.loadMore()
                assertTrue(started.await(2, TimeUnit.SECONDS))
                activity.findViewById<EditText>(R.id.search_input).setText("新词")
                activity.findViewById<View>(R.id.search_go).performClick()
                release.countDown(); finish(activity)
                val list = activity.findViewById<RecyclerView>(R.id.search_list)
                val adapter = list.adapter as SearchResultAdapter
                val holder = adapter.onCreateViewHolder(list, 0)
                adapter.onBindViewHolder(holder, 0)
                assertEquals("示例剧新词", holder.title.text.toString())
                assertEquals(1, adapter.itemCount)
                assertEquals("新词", requests.last().first)
                assertNull(requests.last().second)
            } finally { release.countDown() }
        }
    }

    @Test fun rejectedContinuationKeepsContentAndRestartUsesFirstPage() {
        val requests = mutableListOf<SearchCursor?>()
        host({ _, next, _ ->
            requests += next
            if (next != null) throw NewApiClient.ApiException("business", NewApiClient.ApiException.Kind.BUSINESS)
            SearchPage(listOf(entry("1")), cursor())
        }) { activity ->
            start(activity)
            activity.loadMore(); finish(activity)
            val feedback = activity.findViewById<TextView>(R.id.search_feedback)
            assertEquals("暂时无法继续，点击重新搜索", feedback.text.toString())
            assertEquals(1, activity.findViewById<RecyclerView>(R.id.search_list).adapter!!.itemCount)
            feedback.performClick(); finish(activity)
            assertNull(requests.last())
        }
    }

    @Test fun scrollingLoadsOnlyOnePageAndKeepsReadingPosition() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        host({ _, next, _ ->
            calls.incrementAndGet()
            if (next == null) SearchPage((1..12).map { entry(it.toString()) }, cursor())
            else {
                started.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                SearchPage(listOf(entry("13")))
            }
        }) { activity ->
            try {
                start(activity)
                val decor = activity.window.decorView
                decor.measure(View.MeasureSpec.makeMeasureSpec(393, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, 393, 780)
                val list = activity.findViewById<RecyclerView>(R.id.search_list)
                list.scrollBy(0, 10000)
                assertTrue(started.await(2, TimeUnit.SECONDS))
                val position = (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition()
                activity.loadMore()
                release.countDown(); finish(activity)
                assertEquals(2, calls.get())
                assertEquals(13, list.adapter!!.itemCount)
                assertTrue(position > 0)
                assertEquals(position, (list.layoutManager as androidx.recyclerview.widget.LinearLayoutManager).findFirstVisibleItemPosition())
            } finally { release.countDown() }
        }
    }

    @Test fun richMetadataAndDisabledStateResetWhenHolderIsReused() {
        host({ _, _, _ -> SearchPage(emptyList()) }) { activity ->
            val adapter = SearchResultAdapter {}
            val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
            adapter.submit(listOf(entry("1").copy(playable = false)))
            adapter.onBindViewHolder(holder, 0)
            assertEquals("8.1 分", holder.score.text.toString())
            assertTrue(holder.plays.text.contains("更新到第38集"))
            assertFalse(holder.itemView.isEnabled)
            adapter.submit(listOf(entry("2").let { it.copy(drama = it.drama.copy(
                score = "", category = "", hotValue = "", playCount = 0, tag = null, subTitle = ""),
                recommendation = "", episodeText = "") }))
            adapter.onBindViewHolder(holder, 0)
            for (view in listOf(holder.score, holder.tag, holder.meta, holder.plays, holder.recommendation, holder.synopsis))
                assertEquals(View.GONE, view.visibility)
            assertTrue(holder.itemView.isEnabled)
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rendersCompactCardsAtNormalAndLargeTextSizes() {
        // long: 用原生文字栅格化检查真实布局，覆盖窄屏、大字体和深色；图片用空封面避免测试访问网络。
        for (night in listOf(false, true)) for (scale in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setQualifiers(if (night) "w320dp-h780dp-port-night" else "w393dp-h780dp-port-notnight")
            RuntimeEnvironment.setFontScale(scale)
            host({ _, _, _ -> SearchPage(listOf(entry("第一季"), entry("第二季")), cursor()) }) { activity ->
                start(activity)
                val decor = activity.window.decorView
                val width = ((if (night) 320 else 393) * activity.resources.displayMetrics.density).toInt()
                val height = (780 * activity.resources.displayMetrics.density).toInt()
                decor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, width, height)
                val list = activity.findViewById<RecyclerView>(R.id.search_list)
                assertTrue(list.childCount > 0)
                val card = list.getChildAt(0)
                val title = card.findViewById<TextView>(R.id.title)
                val synopsis = card.findViewById<TextView>(R.id.search_synopsis)
                assertTrue(title.width > 0)
                assertTrue(synopsis.height > 0)
                assertTrue(synopsis.bottom <= (synopsis.parent as View).height)
                assertTrue(activity.findViewById<View>(R.id.search_feedback).height >= 48 * activity.resources.displayMetrics.density)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                decor.draw(Canvas(bitmap))
                val target = File("build/reports/search-ui/search-${if (night) "dark" else "light"}-$scale.png")
                target.parentFile?.mkdirs()
                target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
        RuntimeEnvironment.setFontScale(1f)
    }
}
