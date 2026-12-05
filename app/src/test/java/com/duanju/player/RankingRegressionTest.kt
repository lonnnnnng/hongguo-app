package com.duanju.player

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h780dp-port")
@LooperMode(LooperMode.Mode.PAUSED)
class RankingRegressionTest {
    private val all = RankingSelection()
    private val comic = RankingSelection("comic_series_rank", "comic_series_hot_rank")
    private val catalog get() = listOf(RankingCategory("all", "全部", listOf(RankingBoard(all.board, "热播榜", filterGroups = filterGroups))),
        RankingCategory("comic_series_rank", "漫剧", listOf(RankingBoard(comic.board, "推荐榜"))),
        RankingCategory("character", "角色", emptyList()))
    private fun entry(id: String) = RankingEntry("video:$id", "短剧$id", null, 1, "100万热度", "全20集", "", id, 20)
    private val filterGroups = listOf(
        RankingFilterGroup("gender", "综合", listOf(RankingFilterOption("", "总榜"), RankingFilterOption("gender_female", "女频"))),
        RankingFilterGroup("genre", "主题情节", listOf(RankingFilterOption("cate_37", "穿越")))
    )
    private fun page(choice: RankingSelection, id: String = "1", next: Boolean = true) = RankingPage(listOf(entry(id)), catalog,
        if (next) RankingCursor(choice, 10, "session-${choice.category}", "", id, listOf("video:$id")) else null,
        filterGroups = if (choice.category == "all") filterGroups else emptyList(), selectedFilter = choice.panelFilter)

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun filterEntryStaysAtBoardToolbarRightAndApplyingFilterStartsItsOwnPage() {
        val requests = mutableListOf<Pair<RankingSelection, RankingCursor?>>()
        host({ _, choice, cursor, _ -> requests += choice to cursor; page(choice) }) { activity, fragment ->
            val toolbar = activity.findViewById<View>(R.id.ranking_board_toolbar)
            val filter = activity.findViewById<TextView>(R.id.ranking_filter_button)
            val decor = activity.window.decorView
            decor.measure(View.MeasureSpec.makeMeasureSpec(393, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
            decor.layout(0, 0, 393, 780)
            assertEquals(View.VISIBLE, filter.visibility)
            assertEquals("分类", filter.text.toString())
            assertEquals(toolbar.width, filter.right)
            assertTrue(activity.findViewById<View>(R.id.ranking_board_scroll).right <= filter.left)
            capture(decor, "ranking-filter-entry.png")
            filter.performClick()
            val dialog = ShadowDialog.getLatestDialog()
            val groups = dialog.findViewById<LinearLayout>(R.id.filter_groups)
            assertEquals(2, groups.childCount)
            (0 until groups.childCount).map { groups.getChildAt(it) as TextView }
                .first { it.text == "主题情节" }.performClick()
            val items = dialog.findViewById<LinearLayout>(R.id.filter_items)
            val sheetDecor = dialog.window!!.decorView
            sheetDecor.measure(View.MeasureSpec.makeMeasureSpec(393, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(780, View.MeasureSpec.EXACTLY))
            sheetDecor.layout(0, 0, 393, 780)
            shadowOf(Looper.getMainLooper()).idle()
            capture(sheetDecor, "ranking-filter-sheet.png")
            val travel = (0 until items.childCount).mapNotNull { row ->
                val child = items.getChildAt(row) as? LinearLayout ?: return@mapNotNull null
                (0 until child.childCount).mapNotNull { child.getChildAt(it) as? TextView }.firstOrNull { it.text == "穿越" }
            }.first()
            travel.performClick()
            finish(fragment)
            assertEquals(all.copy(panelFilter = "cate_37"), requests.last().first)
            assertNull(requests.last().second)
            assertEquals("穿越", filter.text.toString())
            assertEquals("分类筛选，当前：穿越", filter.contentDescription.toString())
        }
    }

    @Test fun filteredBoardUsesSeparateCursorAndRestoresCachedTotalWithoutAnotherRequest() {
        val requests = mutableListOf<Pair<RankingSelection, RankingCursor?>>()
        host({ _, choice, cursor, _ -> requests += choice to cursor; page(choice, "${choice.panelFilter.ifBlank { "total" }}-${requests.size}") }) { activity, fragment ->
            fragment.select(all.copy(panelFilter = "cate_37")); finish(fragment)
            fragment.load(false); finish(fragment)
            assertEquals("cate_37", requests.last().second!!.selection.panelFilter)
            activity.findViewById<LinearLayout>(R.id.ranking_categories).findViewWithTag<View>(comic.category).performClick()
            finish(fragment)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.ranking_filter_button).visibility)
            activity.findViewById<LinearLayout>(R.id.ranking_categories).findViewWithTag<View>(all.category).performClick()
            finish(fragment)
            assertEquals("穿越", activity.findViewById<TextView>(R.id.ranking_filter_button).text.toString())
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
            activity.findViewById<View>(R.id.ranking_filter_button).performClick()
            ShadowDialog.getLatestDialog().findViewById<View>(R.id.filter_reset).performClick()
            finish(fragment)
            assertEquals("分类", activity.findViewById<TextView>(R.id.ranking_filter_button).text.toString())
            assertEquals(4, requests.size)
            assertEquals(listOf(all, all.copy(panelFilter = "cate_37"), all.copy(panelFilter = "cate_37"), comic), requests.map { it.first })
            assertEquals(1, activity.findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
        }
    }

    @Test fun serverResetDoesNotCacheTotalResultsUnderRejectedFilter() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<RankingSelection>()
        host({ _, choice, _, _ ->
            requests += choice
            page(choice, if (choice.panelFilter.isEmpty()) "total" else "wrong").copy(selectedFilter = "")
        }) { activity, fragment ->
            fragment.select(all.copy(panelFilter = "cate_37")); finish(fragment)
            assertEquals("分类", activity.findViewById<TextView>(R.id.ranking_filter_button).text.toString())
            assertEquals("短剧total", adapterTitle(activity))
            fragment.select(all.copy(panelFilter = "cate_37")); finish(fragment)
            assertEquals(3, requests.size)
        }
    }

    @Test fun homepageSearchAndIndependentBoardsKeepTheirOwnPages() {
        val calls = mutableListOf<Pair<RankingSelection, RankingCursor?>>()
        host({ _, choice, cursor, _ -> calls += choice to cursor; page(choice, if (cursor == null) choice.category else "second", cursor == null) }) { activity, fragment ->
            assertTrue(activity.findViewById<View>(R.id.nav_item_ranking).isSelected)
            assertEquals(4, activity.findViewById<LinearLayout>(R.id.bottom_nav).childCount)
            fragment.select(comic); finish(fragment)
            fragment.load(false); finish(fragment)
            fragment.select(all); finish(fragment)
            fragment.select(comic); finish(fragment)
            assertEquals(3, calls.size)
            assertEquals(comic, calls[2].second!!.selection)
            assertEquals("session-comic_series_rank", calls[2].second!!.session)
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
            activity.findViewById<View>(R.id.search_pill).performClick()
            assertEquals(SearchActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
        }
    }

    @Test fun refreshFailureKeepsCursorAndRetryStillRefreshes() {
        val cursors = mutableListOf<RankingCursor?>()
        host({ _, choice, cursor, _ ->
            cursors += cursor
            if (cursors.size == 2) throw java.io.IOException("fixture")
            page(choice)
        }) { activity, fragment ->
            fragment.load(true); finish(fragment)
            assertEquals(1, activity.findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
            activity.findViewById<View>(R.id.ranking_feedback).performClick(); finish(fragment)
            fragment.load(false); finish(fragment)
            assertNull(cursors[1]); assertNull(cursors[2]); assertEquals(10, cursors[3]!!.offset)
        }
    }

    @Test fun directoryRefreshMovesSelectionToAnExistingBoard() {
        var requests = 0
        host({ _, choice, _, _ ->
            requests++
            if (requests == 1) page(choice)
            else RankingPage(listOf(entry("new")), listOf(catalog[1]), null)
        }) { activity, fragment ->
            fragment.load(true); finish(fragment); finish(fragment)
            val categories = activity.findViewById<LinearLayout>(R.id.ranking_categories)
            assertEquals(1, categories.childCount)
            assertTrue(categories.getChildAt(0).isSelected)
            assertEquals("comic_series_rank", categories.getChildAt(0).tag)
            val boards = activity.findViewById<LinearLayout>(R.id.ranking_boards)
            assertTrue(boards.getChildAt(0).isSelected)
            assertEquals(3, requests)
        }
    }

    @Test fun personAndUpcomingRowsNeverLaunchVideoDetails() {
        val people = RankingEntry("person:123", "演员示例", null, 1, "100万星光", "近期作品", "介绍",
            kind = RankingEntry.Kind.PERSON, playable = false)
        val reserve = RankingEntry("video:456", "预约示例", null, 2, "100万期待", "预计上线", "",
            seriesId = "456", kind = RankingEntry.Kind.UPCOMING, playable = false)
        host({ _, _, _, _ -> RankingPage(listOf(people, reserve), catalog, null) }) { activity, _ ->
            val grid = activity.findViewById<RecyclerView>(R.id.ranking_grid)
            val adapter = grid.adapter as RankingAdapter
            for (index in 0..1) {
                val holder = adapter.onCreateViewHolder(grid, 0)
                adapter.onBindViewHolder(holder, index)
                holder.itemView.performClick()
                assertNull(shadowOf(activity).nextStartedActivity)
                val dialog = ShadowDialog.getLatestDialog()
                assertTrue(dialog.isShowing)
                dialog.dismiss()
            }
        }
    }

    @Test fun activityRecreationRetainsLoadedPagesAndSelectedBoardWithoutNetwork() {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        var requests = 0
        controller.get().supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentPreAttached(fm: FragmentManager, fragment: Fragment, context: Context) {
                if (fragment is RankingFragment) fragment.pageLoader = { _, choice, cursor, _ ->
                    requests++
                    page(choice, if (cursor == null) "first" else "second", cursor == null)
                }
            }
        }, false)
        try {
            controller.setup()
            var fragment = controller.get().supportFragmentManager.findFragmentByTag("ranking") as RankingFragment
            finish(fragment)
            fragment.select(comic); finish(fragment)
            fragment.load(false); finish(fragment)
            controller.recreate()
            fragment = controller.get().supportFragmentManager.findFragmentByTag("ranking") as RankingFragment
            finish(fragment)
            assertEquals(3, requests)
            assertEquals(2, controller.get().findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
            val boards = controller.get().findViewById<LinearLayout>(R.id.ranking_boards)
            assertEquals(comic.board, boards.getChildAt(0).tag)
            assertTrue(boards.getChildAt(0).isSelected)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun lateOldBoardCannotReplaceTheSelectedBoard() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = java.util.concurrent.CopyOnWriteArrayList<RankingSelection>()
        host({ _, choice, _, _ ->
            requests += choice
            if (choice == comic) {
                started.countDown()
                while (release.count > 0) { try { release.await(2, TimeUnit.SECONDS) } catch (_: InterruptedException) {} }
            }
            page(choice, choice.category)
        }) { activity, fragment ->
            try {
                fragment.select(comic); assertTrue(started.await(2, TimeUnit.SECONDS))
                fragment.select(all)
                release.countDown(); finish(fragment)
                val grid = activity.findViewById<RecyclerView>(R.id.ranking_grid)
                val adapter = grid.adapter as RankingAdapter
                val holder = adapter.onCreateViewHolder(grid, 0); adapter.onBindViewHolder(holder, 0)
                assertEquals("短剧all", holder.title.text.toString())
                fragment.select(comic)
                finish(fragment)
                assertEquals(listOf(all, comic), requests)
                assertEquals("短剧comic_series_rank", adapterTitle(activity))
            } finally { release.countDown() }
        }
    }

    @Test fun switchingAwayAndBackWhileRequestRunsDoesNotDuplicateRequest() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = java.util.concurrent.CopyOnWriteArrayList<RankingSelection>()
        host({ _, choice, _, _ ->
            requests += choice
            if (choice == comic) {
                started.countDown()
                assertTrue("fixture release timed out", release.await(3, TimeUnit.SECONDS))
            }
            page(choice, choice.category)
        }) { _, fragment ->
            try {
                fragment.select(comic)
                assertTrue(started.await(2, TimeUnit.SECONDS))
                fragment.select(all)
                fragment.select(comic)
                assertEquals(listOf(all, comic), requests)
                release.countDown()
                finish(fragment)
                assertEquals(listOf(all, comic), requests)
            } finally { release.countDown() }
        }
    }

    private fun adapterTitle(activity: MainActivity): String {
        val grid = activity.findViewById<RecyclerView>(R.id.ranking_grid)
        val adapter = grid.adapter as RankingAdapter
        val holder = adapter.onCreateViewHolder(grid, 0)
        adapter.onBindViewHolder(holder, 0)
        return holder.title.text.toString()
    }

    @Test fun emptyContinuationPausesAutomaticPagingButManualContinuationResumes() {
        val cursors = java.util.concurrent.CopyOnWriteArrayList<Int>()
        host({ _, choice, cursor, _ ->
            val offset = cursor?.offset ?: 0
            cursors += offset
            page(choice).copy(items = if (offset == 10) emptyList() else listOf(entry("$offset")),
                next = RankingCursor(choice, offset + 10, "session", "", "", emptyList()))
        }) { activity, fragment ->
            fragment.loadMoreAutomatically(); finish(fragment)
            fragment.loadMoreAutomatically(); finish(fragment)
            assertEquals(listOf(0, 10), cursors)
            assertTrue(activity.findViewById<TextView>(R.id.ranking_feedback).text.contains("点击继续"))
            activity.findViewById<View>(R.id.ranking_feedback).performClick(); finish(fragment)
            assertEquals(2, activity.findViewById<RecyclerView>(R.id.ranking_grid).adapter!!.itemCount)
            fragment.loadMoreAutomatically(); finish(fragment)
            assertEquals(listOf(0, 10, 20, 30), cursors)
        }
    }

    @Test fun secondWorkerLoadsCurrentFilterAndOldResponseCannotRestoreOldCatalog() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val filtered = all.copy(panelFilter = "cate_37")
        val updatedCatalog = catalog.map { it.copy(name = "新版${it.name}") }
        host({ _, choice, _, _ ->
            if (choice == comic) { started.countDown(); release.await() }
            page(choice, choice.category).let { if (choice == filtered) it.copy(categories = updatedCatalog) else it }
        }) { activity, fragment ->
            try {
                fragment.select(comic); assertTrue(started.await(2, TimeUnit.SECONDS))
                fragment.select(filtered)
                awaitRanking { activity.findViewById<View>(R.id.ranking_loading).visibility == View.GONE }
                val state = androidx.lifecycle.ViewModelProvider(fragment)[RankingState::class.java]
                assertEquals("新版全部", state.categories.first().name)
                fragment.select(comic)
                release.countDown(); finish(fragment)
                assertEquals("新版全部", state.categories.first().name)
                assertEquals("短剧comic_series_rank", adapterTitle(activity))
            } finally { release.countDown() }
        }
    }

    @Test fun removedFilterLateResponseCannotReenterCache() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val filtered = all.copy(panelFilter = "cate_37")
        val withoutFilters = catalog.map { it.copy(boards = it.boards.map { board -> board.copy(filterGroups = emptyList()) }) }
        host({ _, choice, _, _ ->
            if (choice == filtered) {
                started.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
            }
            page(choice).let { if (choice == comic) it.copy(categories = withoutFilters) else it }
        }) { _, fragment ->
            try {
                fragment.select(filtered); assertTrue(started.await(2, TimeUnit.SECONDS))
                fragment.select(comic)
                val state = androidx.lifecycle.ViewModelProvider(fragment)[RankingState::class.java]
                awaitRanking { state.categories == withoutFilters }
                assertFalse(filtered in state.inFlight)
                release.countDown(); finish(fragment)
                assertFalse(filtered in state.pages)
                assertFalse(filtered in state.visits)
            } finally { release.countDown() }
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-night")
    fun smallScreenLargeFontKeepsSelectorsAndFeedbackAboveNavigation() {
        RuntimeEnvironment.setFontScale(1.3f)
        try {
            host({ _, choice, _, _ -> page(choice) }) { activity, _ ->
                val decor = activity.window.decorView
                decor.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(568, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, 320, 568)
                for (id in listOf(R.id.search_pill, R.id.ranking_categories, R.id.ranking_boards)) {
                    val view = activity.findViewById<View>(id)
                    assertTrue(view.height >= 48)
                    assertTrue(view.top >= 0)
                }
                val category = activity.findViewById<LinearLayout>(R.id.ranking_categories).getChildAt(0) as ViewGroup
                val filter = activity.findViewById<View>(R.id.ranking_filter_button)
                val toolbar = activity.findViewById<View>(R.id.ranking_board_toolbar)
                assertEquals(toolbar.width, filter.right)
                assertTrue(activity.findViewById<View>(R.id.ranking_board_scroll).right <= filter.left)
                val visibleLabel = category.getChildAt(0)
                assertEquals((48 * activity.resources.displayMetrics.density).toInt(), category.height)
                assertEquals((30 * activity.resources.displayMetrics.density).toInt(), visibleLabel.height)
                val feedback = activity.findViewById<TextView>(R.id.ranking_feedback)
                val at = IntArray(2).also { feedback.getLocationOnScreen(it) }
                val nav = IntArray(2).also { activity.findViewById<View>(R.id.bottom_nav).getLocationOnScreen(it) }
                assertTrue(at[1] + feedback.height < nav[1])
            }
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    private fun host(loader: (Context, RankingSelection, RankingCursor?, com.duanju.player.core.TaskCancellation) -> RankingPage,
                     check: (MainActivity, RankingFragment) -> Unit) {
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.get().supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentPreAttached(fm: FragmentManager, fragment: Fragment, context: Context) {
                if (fragment is RankingFragment) fragment.pageLoader = loader
            }
        }, false)
        try {
            controller.setup()
            val fragment = controller.get().supportFragmentManager.findFragmentByTag("ranking") as RankingFragment
            finish(fragment)
            check(controller.get(), fragment)
        } finally { controller.pause().stop().destroy() }
    }
    private fun finish(fragment: RankingFragment) {
        finishRanking(fragment)
    }

    private fun capture(view: View, name: String) {
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bitmap))
        val target = java.io.File("build/reports/ranking-filter-ui", name).apply { parentFile?.mkdirs() }
        target.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
