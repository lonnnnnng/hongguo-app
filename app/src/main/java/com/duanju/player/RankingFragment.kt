package com.duanju.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.*

/** long: 页面重建继续使用当前会话列表和游标，不把服务端会话令牌写进持久存储。 */
class RankingState : ViewModel() {
    var selection = RankingSelection()
    var categories: List<RankingCategory> = emptyList()
    val pages = LinkedHashMap<RankingSelection, PageState>()
    val chosenBoards = HashMap<String, String>()
    val chosenFilters = HashMap<RankingSelection, String>()
    val inFlight = HashMap<RankingSelection, TaskCancellation>()
    val futures = HashMap<RankingSelection, java.util.concurrent.Future<*>>()
    val failures = HashMap<RankingSelection, Boolean>()
    val visits = HashMap<RankingSelection, Long>()
    var visitNumber = 0L
    var requestNumber = 0L
    var catalogRequest = 0L
    data class PageState(val items: List<RankingEntry>, val next: RankingCursor?, val description: String,
        var scroll: Parcelable? = null, val automaticPagingPaused: Boolean = false)

    fun visit(choice: RankingSelection) { visits[choice] = ++visitNumber }
    fun trimPages() {
        // long: 保留当前页面及续页正在合并的列表，其余结果按最近访问淘汰；完成顺序不冒充用户访问。
        fun candidates() = pages.keys.filter { it != selection && it !in inFlight }.sortedBy { visits[it] ?: 0 }
        while (pages.size > 24 || pages.filterKeys { it != selection }.values.sumOf { it.items.size } > 4000) {
            val key = candidates().firstOrNull() ?: break
            pages.remove(key); failures.remove(key); visits.remove(key)
        }
        failures.keys.filter { it != selection && it !in inFlight }.sortedBy { visits[it] ?: 0 }
            .take((failures.size - 24).coerceAtLeast(0)).forEach { failures.remove(it) }
        // long: 刷新失败不改变已有页面的访问顺序；取消或移除的选择只清理已经没有归属的记录。
        visits.keys.removeAll { it != selection && it !in pages && it !in failures && it !in inFlight }
    }
}

/** long: 每个榜保留独立列表、游标和滚动位置；切榜只换展示，迟到的旧请求不能写入新榜。 */
class RankingFragment : Fragment() {
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var grid: RecyclerView
    private lateinit var adapter: RankingAdapter
    private lateinit var loading: ProgressBar
    private lateinit var feedback: TextView
    private lateinit var categoryRow: LinearLayout
    private lateinit var boardRow: LinearLayout
    private lateinit var description: TextView
    private lateinit var filterButton: TextView
    private var filterSheet: BottomSheetDialog? = null
    private val requests = RankingRequests()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var state: RankingState
    private var selection: RankingSelection
        get() = state.selection
        set(value) { state.selection = value }
    private var categories: List<RankingCategory>
        get() = state.categories
        set(value) { state.categories = value }
    private val pages get() = state.pages
    private val chosenBoards get() = state.chosenBoards
    private val failedRefresh get() = state.failures[selection]
    internal var pageLoader: (Context, RankingSelection, RankingCursor?, TaskCancellation) -> RankingPage = { _, choice, cursor, task ->
        NewApiClient.rankingPage(choice, cursor, task)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        state = ViewModelProvider(this)[RankingState::class.java]
        if (pages.isEmpty()) savedInstanceState?.let {
            selection = RankingSelection(it.getString("category", "all"), it.getString("board", "ranklist_hot_play_sc"),
                it.getString("panelFilter", ""))
        }
        chosenBoards[selection.category] = selection.board
        state.chosenFilters[selection.copy(panelFilter = "")] = selection.panelFilter
        state.visit(selection)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_ranking, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        swipe = view.findViewById(R.id.ranking_swipe)
        grid = view.findViewById(R.id.ranking_grid)
        loading = view.findViewById(R.id.ranking_loading)
        feedback = view.findViewById(R.id.ranking_feedback)
        categoryRow = view.findViewById(R.id.ranking_categories)
        boardRow = view.findViewById(R.id.ranking_boards)
        description = view.findViewById(R.id.ranking_description)
        filterButton = view.findViewById(R.id.ranking_filter_button)
        filterButton.setOnClickListener { showFilters() }
        view.findViewById<View>(R.id.search_pill).setOnClickListener { openSearch() }
        adapter = RankingAdapter(::openEntry)
        grid.layoutManager = LinearLayoutManager(requireContext())
        grid.adapter = adapter
        swipe.setColorSchemeResources(R.color.accent)
        swipe.setOnRefreshListener { load(true) }
        feedback.setOnClickListener { load(failedRefresh ?: false) }
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && !recyclerView.canScrollVertically(1)) loadMoreAutomatically()
            }
        })
        renderSelectors()
        renderPage()
        pages[selection]?.scroll?.let { grid.layoutManager?.onRestoreInstanceState(it) }
        ensurePageLoaded()
    }

    private fun renderSelectors() {
        categoryRow.removeAllViews()
        boardRow.removeAllViews()
        val entries = categories.ifEmpty { listOf(RankingCategory("all", "全部", listOf(RankingBoard("ranklist_hot_play_sc", "热播榜")))) }
        entries.forEach { category ->
            categoryRow.addView(choiceView(category.name, category.id == selection.category, category = true) {
                val board = chosenBoards[category.id]?.takeIf { chosen -> category.boards.any { it.id == chosen } }
                    ?: category.boards.firstOrNull()?.id.orEmpty()
                selectBoard(category.id, board)
            }.apply { tag = category.id })
        }
        val boards = entries.firstOrNull { it.id == selection.category }?.boards.orEmpty()
        boards.forEach { board ->
            boardRow.addView(choiceView(board.name, board.id == selection.board, category = false) {
                selectBoard(selection.category, board.id)
            }.apply { tag = board.id })
        }
        (boardRow.parent as View).visibility = if (boards.isEmpty()) View.GONE else View.VISIBLE
        val groups = currentFilterGroups()
        val selectedName = groups.flatMap { it.options }.firstOrNull { it.id == selection.panelFilter }?.name
        filterButton.visibility = if (groups.isNotEmpty()) View.VISIBLE else View.GONE
        filterButton.text = if (selection.panelFilter.isEmpty()) "分类" else selectedName ?: "分类"
        filterButton.isSelected = selection.panelFilter.isNotEmpty()
        val filterColor = ContextCompat.getColor(requireContext(), if (filterButton.isSelected)
            R.color.home_filter_selected_foreground else R.color.home_filter_foreground)
        filterButton.setTextColor(filterColor)
        filterButton.compoundDrawablesRelative.forEach { it?.mutate()?.setTint(filterColor) }
        filterButton.contentDescription = "分类筛选，当前：${selectedName ?: "总榜"}"
        requireView().findViewById<View>(R.id.ranking_board_toolbar).visibility =
            if (boards.isEmpty() && groups.isEmpty()) View.GONE else View.VISIBLE
        // long: 当前选项始终可见，窄屏通过横向滚动访问其余分类，不挤成多行遮挡内容。
        listOf(categoryRow, boardRow).forEach { row ->
            row.post { (0 until row.childCount).map { row.getChildAt(it) }.firstOrNull { it.isSelected }
                ?.let { it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true) } }
        }
    }

    private fun currentFilterGroups(): List<RankingFilterGroup> = categories.firstOrNull { it.id == selection.category }
        ?.boards?.firstOrNull { it.id == selection.board }?.filterGroups.orEmpty()

    private fun selectBoard(category: String, board: String) {
        val base = RankingSelection(category, board)
        val groups = categories.firstOrNull { it.id == category }?.boards?.firstOrNull { it.id == board }?.filterGroups.orEmpty()
        // long: 切榜只恢复这个榜仍存在的题材，不能把真人剧的题材直接带到漫剧或人物榜。
        val remembered = state.chosenFilters[base].orEmpty().takeIf { id -> groups.any { group -> group.options.any { it.id == id } } }.orEmpty()
        select(base.copy(panelFilter = remembered))
    }

    private fun showFilters() {
        if (filterSheet?.isShowing == true || currentFilterGroups().isEmpty()) return
        val owner = selection
        filterSheet = RankingFilterSheet.show(requireContext(), currentFilterGroups(), owner.panelFilter) { filter ->
            if (view != null && selection == owner) select(owner.copy(panelFilter = filter))
        }.also { sheet -> sheet.setOnDismissListener { if (filterSheet === sheet) filterSheet = null } }
    }

    private fun choiceView(label: String, selected: Boolean, category: Boolean, action: () -> Unit): View =
        android.widget.FrameLayout(requireContext()).apply {
            // long: 点击区保持48dp，标签用30dp轻底色与更小横向留白，密集筛选仍能方便点按。
            minimumHeight = dp(48)
            minimumWidth = dp(48)
            isFocusable = true
            isClickable = true
            isSelected = selected
            contentDescription = label
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply {
                marginEnd = dp(if (category) 4 else 3)
            }
            setOnClickListener { action() }
            val text = TextView(context).apply {
                this.text = label
                textSize = 13f
                includeFontPadding = false
                gravity = android.view.Gravity.CENTER
                setPadding(dp(if (category) 7 else 9), 0, dp(if (category) 7 else 9), 0)
                maxLines = 1
                setTextColor(ContextCompat.getColor(context,
                    if (selected) R.color.home_filter_selected_foreground else R.color.home_filter_foreground))
                if (!category && selected) setBackgroundResource(R.drawable.bg_ranking_board_selected)
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(30), android.view.Gravity.CENTER)
            }
            addView(text)
            if (category && selected) {
                addView(View(context).apply {
                    setBackgroundColor(ContextCompat.getColor(context, R.color.accent))
                    layoutParams = android.widget.FrameLayout.LayoutParams(dp(20), dp(2), android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL)
                })
            }
        }

    internal fun select(choice: RankingSelection) {
        if (choice == selection) return
        pages[selection]?.scroll = grid.layoutManager?.onSaveInstanceState()
        selection = choice
        state.visit(choice)
        requests.prioritize(choice)
        state.trimPages()
        chosenBoards[choice.category] = choice.board
        state.chosenFilters[choice.copy(panelFilter = "")] = choice.panelFilter
        swipe.isRefreshing = false
        renderSelectors()
        renderPage()
        grid.scrollToPosition(0)
        pages[choice]?.scroll?.let { grid.layoutManager?.onRestoreInstanceState(it) }
        ensurePageLoaded()
    }

    private fun ensurePageLoaded() {
        // long: 首次进入才取数据；切回未结束的同榜请求只恢复 loading，不能当成手动刷新取消重发。
        if (selection !in pages && selection !in state.inFlight && selection !in state.failures) load(true)
        else renderLoadingState()
    }

    internal val requestsIdle get() = requests.isIdle && state.inFlight.isEmpty()
    internal fun loadMoreAutomatically() {
        if (selection !in state.inFlight && failedRefresh == null && pages[selection]?.automaticPagingPaused == false) load(false)
    }

    private fun known(choice: RankingSelection): Boolean = categories.isEmpty() || categories.any { category ->
        category.id == choice.category && if (category.boards.isEmpty()) choice.board.isEmpty()
        else category.boards.any { board -> board.id == choice.board && (choice.panelFilter.isEmpty() ||
            board.filterGroups.any { group -> group.options.any { it.id == choice.panelFilter } }) }
    }

    private fun normalize(choice: RankingSelection): RankingSelection {
        val category = categories.firstOrNull { it.id == choice.category } ?: categories.firstOrNull() ?: return choice
        val board = category.boards.firstOrNull { it.id == choice.board } ?: category.boards.firstOrNull()
        val filter = choice.panelFilter.takeIf { category.id == choice.category && board?.id == choice.board &&
            (it.isEmpty() || board.filterGroups.any { group -> group.options.any { option -> option.id == it } }) }.orEmpty()
        return RankingSelection(category.id, board?.id.orEmpty(), filter)
    }

    internal fun load(refresh: Boolean) {
        if (!isAdded || view == null) return
        val choice = selection
        if (refresh) {
            state.inFlight.remove(choice)?.cancel()
            state.futures.remove(choice)?.cancel(true)
        } else if (choice in state.inFlight) return
        val cursor = if (refresh) null else pages[choice]?.next ?: return
        // long: 快速扫过大量分类时限制在途与排队总量，最旧非当前请求可取消并在回访时重取。
        if (state.inFlight.size >= 12) state.inFlight.keys.filter { it != choice }
            .minByOrNull { state.visits[it] ?: 0 }?.let { old ->
                state.inFlight.remove(old)?.cancel(); state.futures.remove(old)?.cancel(true)
            }
        val task = TaskCancellation()
        val requestNumber = ++state.requestNumber
        state.inFlight[choice] = task
        state.failures.remove(choice)
        swipe.isRefreshing = refresh && pages[choice] != null
        renderLoadingState()
        val context = requireContext().applicationContext
        state.futures[choice] = requests.submit(choice) {
            val result = runCatching { pageLoader(context, choice, cursor, task) }
            main.post {
                if (state.inFlight[choice] !== task) return@post
                state.inFlight.remove(choice)
                state.futures.remove(choice)
                if (task.isCancelled) return@post
                val visible = isAdded && view != null && choice == selection
                result.onSuccess { page ->
                    val newCatalog = visible && page.categories.isNotEmpty() && requestNumber >= state.catalogRequest
                    if (newCatalog) {
                        state.catalogRequest = requestNumber
                        categories = page.categories
                        pages.keys.removeAll { !known(it) }
                        state.failures.keys.removeAll { !known(it) }
                        state.inFlight.keys.filter { !known(it) }.forEach {
                            state.inFlight.remove(it)?.cancel(); state.futures.remove(it)?.cancel(true)
                        }
                        state.trimPages()
                    }
                    // long: 较新目录已删除的榜，迟到的旧响应不能再放回缓存或恢复旧目录。
                    if (!known(choice)) {
                        if (visible) select(normalize(choice))
                        return@post
                    }
                    // long: 服务端明确退回总榜时不能把未过滤结果缓存成原题材；未返回选中态则保留本次选择。
                    if (page.selectedFilter != null && page.selectedFilter != choice.panelFilter) {
                        pages.remove(choice)
                        val base = choice.copy(panelFilter = "")
                        if (state.chosenFilters[base] == choice.panelFilter) state.chosenFilters[base] = page.selectedFilter
                        if (visible) {
                            select(choice.copy(panelFilter = page.selectedFilter))
                        }
                        return@post
                    }
                    // long: 切走的请求只补自己的缓存，不重绑当前列表，否则封面和滚动位置会看起来又加载一遍。
                    val scroll = if (visible) {
                        if (refresh) null else grid.layoutManager?.onSaveInstanceState()
                    } else pages[choice]?.scroll
                    val items = ((if (refresh) emptyList() else pages[choice]?.items.orEmpty()) + page.items).distinctBy { it.id }
                    val added = items.size - if (refresh) 0 else pages[choice]?.items.orEmpty().size
                    pages[choice] = RankingState.PageState(items, page.next, page.description, scroll, added == 0)
                    state.trimPages()
                    if (visible) {
                        swipe.isRefreshing = false
                        if (newCatalog) {
                            val corrected = normalize(choice)
                            if (corrected != choice) { select(corrected); return@post }
                            renderSelectors()
                        }
                        renderPage()
                        if (refresh) grid.scrollToPosition(0)
                        else scroll?.let { grid.layoutManager?.onRestoreInstanceState(it) }
                    }
                }.onFailure {
                    // long: 错误也归属于具体榜，返回时提供重试，不因切换自动重复失败的请求。
                    state.failures[choice] = refresh
                    state.trimPages()
                    if (visible) { swipe.isRefreshing = false; renderLoadingState() }
                }
            }
        }
    }

    private fun renderLoadingState() {
        val loadingCurrent = selection in state.inFlight
        val page = pages[selection]
        loading.visibility = if (loadingCurrent && page == null) View.VISIBLE else View.GONE
        if (loadingCurrent) {
            feedback.text = "正在更新…"
            feedback.isClickable = false
            feedback.visibility = if (page != null) View.VISIBLE else View.GONE
        } else if (failedRefresh != null) {
            feedback.text = if (failedRefresh == true) "加载失败，点击重试" else "加载更多失败，点击重试"
            feedback.isClickable = true
            feedback.visibility = View.VISIBLE
        }
    }

    private fun renderPage() {
        val page = pages[selection]
        adapter.submit(page?.items.orEmpty())
        description.text = page?.description.orEmpty()
        description.visibility = if (description.text.isBlank()) View.GONE else View.VISIBLE
        feedback.visibility = if (page == null) View.GONE else View.VISIBLE
        feedback.isClickable = page?.next != null
        feedback.text = when { page == null -> ""
            page.next != null && page.automaticPagingPaused -> "本页没有新增内容，点击继续加载"
            page.items.isEmpty() -> "此榜单暂无内容，可下拉刷新"
            page.next != null -> "加载更多"
            else -> "已展示全部榜单" }
        renderLoadingState()
    }

    private fun openSearch(keyword: String = "") {
        startActivity(Intent(requireContext(), SearchActivity::class.java).putExtra("query", keyword))
    }

    private fun openEntry(item: RankingEntry) {
        if (item.playable && item.seriesId != null) {
            startActivity(Intent(requireContext(), DetailActivity::class.java).putExtra("dramaId", item.seriesId)
                .putExtra("title", item.title).putExtra("episodes", item.episodes).putExtra("cover", item.cover.orEmpty()))
        } else {
            // long: 人物没有已验证的详情路由，未上线剧也没有正片；保留榜单信息并提供相关搜索，避免错播。
            MaterialAlertDialogBuilder(requireContext()).setTitle(item.title)
                .setMessage((listOf(item.metric, item.subtitle, item.description) + item.tags +
                    if (item.kind == RankingEntry.Kind.UPCOMING) "该剧暂未上线" else "").filter(String::isNotBlank).joinToString("\n\n"))
                .setPositiveButton("搜索相关短剧") { _, _ -> openSearch(item.title) }
                .setNegativeButton("关闭", null).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pages[selection]?.scroll = grid.layoutManager?.onSaveInstanceState()
        outState.putString("category", selection.category)
        outState.putString("board", selection.board)
        outState.putString("panelFilter", selection.panelFilter)
    }

    override fun onDestroyView() {
        filterSheet?.dismiss()
        filterSheet = null
        pages[selection]?.scroll = grid.layoutManager?.onSaveInstanceState()
        super.onDestroyView()
    }

    override fun onDestroy() {
        state.inFlight.values.toList().forEach(TaskCancellation::cancel)
        state.inFlight.clear()
        state.futures.values.forEach { it.cancel(true) }
        state.futures.clear()
        requests.close()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
