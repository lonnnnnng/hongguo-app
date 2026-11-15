package com.duanju.player

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.SeriesAggregator
import com.duanju.player.core.nativeapi.*
import java.util.concurrent.Executors

/** long: 电视独立呈现层；请求、分集身份、历史、设置与手机共用，遥控器无需触屏。 */
class TvActivity : AppCompatActivity() {
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var headerFilters: LinearLayout
    private lateinit var status: TextView
    private lateinit var grid: RecyclerView
    private val executor = Executors.newSingleThreadExecutor()
    private var task = TaskCancellation()
    private var generation = 0L
    private var screen = "ranking"
    private var selection = RankingSelection()
    private var categories = emptyList<RankingCategory>()
    private var rankingCursor: RankingCursor? = null
    private var searchCursor: SearchCursor? = null
    private var keyword = ""
    private var activeDetail: DirectClient.SeriesDetail? = null
    private var seriesOwner: String? = null
    private var detailTargetId: String? = null
    private var detailReturnScreen = "ranking"
    private var browseScreen = "ranking"
    private var retryButton: View? = null
    private var loading = false
    private var focusKey: String? = null
    private var browseSnapshot: BrowseSnapshot? = null
    private var suggestionRow: android.widget.HorizontalScrollView? = null
    private var suggestionBox: LinearLayout? = null
    private var suggestionAction: ((SearchSuggestion) -> Unit)? = null
    private var suggestionCancellation: TaskCancellation? = null
    private var suggestionQuery = ""
    private var searchSubmitted = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val suggestionDebounce = Runnable { fetchSuggestions() }
    private val cards = Cards()
    internal var rankingLoader: (RankingSelection, RankingCursor?, TaskCancellation) -> RankingPage = { s, c, t -> NewApiClient.rankingPage(s, c, t) }
    internal var searchLoader: (String, SearchCursor?, TaskCancellation) -> SearchPage = { k, c, t -> NewApiClient.searchPage(k, c, t) }
    internal var suggestionsLoader: (String, TaskCancellation) -> List<SearchSuggestion> = { k, t -> NewApiClient.suggestions(k, t) }
    internal var detailLoader: (String, TaskCancellation) -> DirectClient.SeriesDetail = { id, t -> NewApiClient.detail(id, "", "", t) }
    internal var seasonsLoader: (DirectClient.SeriesDetail, TaskCancellation) -> List<SeriesAggregator.Season> = { d, t -> NewApiClient.seasons(d.id, "", "", d, t) }

    override fun onCreate(savedInstanceState: Bundle?) {
        delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        root = column().apply { setPadding(dp(32), dp(16), dp(32), dp(16)); setBackgroundColor(Color.rgb(19, 19, 28)) }
        setContentView(root)
        val nav = row()
        nav.addView(button("首页") { showRanking() })
        headerFilters = row()
        nav.addView(headerFilters, LinearLayout.LayoutParams(0, -2, 1f))
        listOf("搜索" to { showSearch() }, "观看历史" to { showHistory() }, "设置" to { showSettings() }).forEach { (name, action) -> nav.addView(button(name, action)) }
        root.addView(nav)
        status = text("", 16).apply { visibility = View.GONE }
        root.addView(status)
        content = column()
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (screen) {
                    "seasons" -> seriesOwner?.let { restoreSeasonList(it) } ?: showRanking()
                    "detail" -> if (detailReturnScreen == "seasons") seriesOwner?.let { restoreSeasonList(it) }
                        ?: showRanking() else restoreBrowse()
                    "ranking" -> finish()
                    else -> showRanking()
                }
            }
        })
        keyword = savedInstanceState?.getString("keyword").orEmpty()
        browseScreen = savedInstanceState?.getString("browseScreen") ?: "ranking"
        selection = RankingSelection(savedInstanceState?.getString("category") ?: "all",
            savedInstanceState?.getString("board") ?: "ranklist_hot_play_sc", savedInstanceState?.getString("filter").orEmpty())
        seriesOwner = savedInstanceState?.getString("seriesOwner")
        detailTargetId = savedInstanceState?.getString("detailTarget")
        detailReturnScreen = savedInstanceState?.getString("detailReturnScreen") ?: browseScreen
        val savedScreen = savedInstanceState?.getString("screen")
        val id = detailTargetId
        if (savedScreen == "seasons" && !seriesOwner.isNullOrEmpty()) restoreSeasonList(seriesOwner!!)
        else if (savedScreen == "detail" && !id.isNullOrEmpty()) showDetail(id, detailReturnScreen)
        else when (savedScreen) {
            "search" -> showSearch()
            "history" -> showHistory()
            "settings" -> showSettings()
            else -> showRanking()
        }
    }

    private fun reset(name: String) {
        clearSuggestions()
        suggestionRow = null; suggestionBox = null; suggestionAction = null; searchSubmitted = false
        task.cancel(); task = TaskCancellation(); generation++
        screen = name; activeDetail = null; loading = false; retryButton = null; content.removeAllViews(); showStatus("", false)
        headerFilters.removeAllViews()
        status.visibility = View.GONE
        if (::grid.isInitialized) grid.adapter = null
        cards.rows.clear()
        grid = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@TvActivity, 4)
            adapter = cards
            clipToPadding = false
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
    }
    private fun attachGrid() = content.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
    private fun showStatus(message: String, visible: Boolean = message.isNotBlank()) {
        status.text = message
        status.visibility = if (visible) View.VISIBLE else View.GONE
    }
    private fun <T> request(load: (TaskCancellation) -> T, accept: (T) -> Unit, retry: () -> Unit) {
        if (loading) return
        val current = ++generation
        task.cancel(); val cancellation = TaskCancellation().also { task = it }
        retryButton?.let { content.removeView(it) }; retryButton = null
        loading = true
        showStatus("加载中…")
        executor.submit {
            val result = runCatching { cancellation.check(); load(cancellation) }
            runOnUiThread {
                if (isDestroyed || isFinishing || cancellation.isCancelled || current != generation) return@runOnUiThread
                loading = false
                result.fold({ showStatus("", false); accept(it) }, {
                    showStatus("加载失败，请重试")
                    retryButton = button("重试", retry).also { button -> content.addView(button, 0); button.post { if (button.isAttachedToWindow) button.requestFocus() } }
                })
            }
        }
    }
    private fun showRanking(snapshot: BrowseSnapshot? = null) {
        reset("ranking"); browseScreen = "ranking"; rankingCursor = null
        val filters = row()
        val genreButton = button("剧种：${categories.firstOrNull { it.id == selection.category }?.name ?: "全部"}") {
            val choices = categories
            choose("剧种", choices.map { it.name }) { i -> selection = RankingSelection(choices[i].id, choices[i].boards.firstOrNull()?.id.orEmpty()); showRanking() }
        }
        val boardButton = button(boardLabel()) {
            val boards = categories.firstOrNull { it.id == selection.category }?.boards.orEmpty()
            choose("榜单", boards.map { it.name }) { i -> selection = selection.copy(board = boards[i].id, panelFilter = ""); showRanking() }
        }
        val filterButton = button(filterLabel()) {
            val groups = categories.firstOrNull { it.id == selection.category }?.boards?.firstOrNull { it.id == selection.board }?.filterGroups.orEmpty()
            val options = groups.flatMap { it.options }.distinctBy { it.id }
            if (options.isEmpty()) showMessage("分类筛选", "当前榜单没有分类选项")
            else choose("分类筛选", options.map { it.name }) { i -> selection = selection.copy(panelFilter = options[i].id); showRanking() }
        }
        filters.addView(genreButton)
        filters.addView(boardButton)
        filters.addView(filterButton)
        filters.addView(refreshButton { showRanking() })
        // long: 筛选与导航共用顶栏，移除标题和更新说明后不保留空白占位。
        headerFilters.addView(filters)
        attachGrid()
        fun page(cursor: RankingCursor?) {
            val requested = selection
            request({ rankingLoader(requested, cursor, it) }, { result ->
                if (result.categories.isNotEmpty()) categories = result.categories
                if (result.selectedFilter != null && result.selectedFilter != selection.panelFilter) {
                    selection = selection.copy(panelFilter = result.selectedFilter); showRanking(); return@request
                }
                genreButton.text = "剧种：${categories.firstOrNull { it.id == selection.category }?.name ?: "全部"}"
                boardButton.text = boardLabel()
                filterButton.text = filterLabel()
                rankingCursor = result.next
                if (cursor == null) cards.rows.clear() else cards.rows.removeAll { it.key == "more" }
                result.items.distinctBy { it.id }.forEach { entry ->
                    if (cards.rows.none { it.key == entry.id }) cards.rows += Card(entry.id, entry.title, entry.cover, entry.subtitle, {
                        if (entry.playable && entry.seriesId != null) { focusKey = entry.id; captureBrowse(); showDetail(entry.seriesId, "ranking") }
                        else showMessage(entry.title, entry.description.ifBlank { "暂不可播放" })
                    })
                }
                if (rankingCursor != null) cards.rows += Card("more", "加载更多", null, "", { page(rankingCursor) })
                cards.refresh(focus = cursor == null)
                if (cards.rows.isEmpty()) showStatus("暂无内容")
            }, { page(cursor) })
        }
        if (snapshot != null) {
            // long: 返回详情时保留已加载分页和卡片闭包，避免焦点回落第一页并重复请求。
            cards.rows.addAll(snapshot.rows)
            rankingCursor = snapshot.rankingCursor
            focusKey = snapshot.focusKey
            cards.refresh(focus = true)
        } else page(null)
    }

    private fun boardLabel(): String = "榜单：" + (categories.firstOrNull { it.id == selection.category }
        ?.boards?.firstOrNull { it.id == selection.board }?.name ?: "热播榜")

    private fun filterLabel(): String {
        val options = categories.firstOrNull { it.id == selection.category }?.boards
            ?.firstOrNull { it.id == selection.board }?.filterGroups.orEmpty().flatMap { it.options }
        val name = if (selection.panelFilter.isBlank()) "总榜" else options.firstOrNull { it.id == selection.panelFilter }?.name ?: "当前分类"
        return "分类：$name"
    }
    private fun showSearch(snapshot: BrowseSnapshot? = null) {
        if (snapshot != null) keyword = snapshot.keyword
        reset("search"); browseScreen = "search"; searchCursor = null
        val bar = row()
        val input = EditText(this).apply {
            id = View.generateViewId(); hint = "输入剧名或演员"; setText(keyword); setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            textSize = 20f; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEARCH
            background = getDrawable(R.drawable.bg_tv_focus); setPadding(dp(12), 0, dp(12), 0)
        }
        bar.addView(input, LinearLayout.LayoutParams(0, dp(56), 1f))
        fun page(cursor: SearchCursor?) {
            val requested = keyword
            request({ searchLoader(requested, cursor, it) }, { result ->
                searchCursor = result.next
                if (cursor == null) cards.rows.clear() else cards.rows.removeAll { it.key == "more" }
                result.items.forEach { entry -> val d = entry.drama
                    if (cards.rows.none { it.key == d.id }) cards.rows += Card(d.id, d.title, d.cover, d.subTitle.orEmpty(), {
                    if (entry.playable) { focusKey = d.id; captureBrowse(); showDetail(d.id, "search") } else showMessage(d.title, "暂不可播放")
                    })
                }
                if (result.restartRequired) cards.rows += Card("more", "重新搜索", null, "", { page(null) })
                else if (searchCursor != null) cards.rows += Card("more", "加载更多", null, "", { page(searchCursor) })
                cards.refresh(focus = cursor == null); showStatus(if (cards.rows.isEmpty()) "没有找到相关短剧" else "方向键选择 · 确认键打开")
            }, { page(cursor) })
        }
        fun submit() {
            val query = input.text.toString().trim()
            if (query.isEmpty() || query.length > 100) { input.error = "请输入1至100字的关键词"; return }
            searchSubmitted = true
            clearSuggestions()
            keyword = query; searchCursor = null
            SearchHistoryStore.add(this, keyword)
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            page(null)
        }
        bar.addView(button("搜索") { submit() })
        input.setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEARCH) { submit(); true } else false }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                // long: 未提交的新词也必须阻止旧请求回填，分页不能携带旧关键词游标。
                if (s.toString().trim() != keyword) {
                    task.cancel(); generation++; loading = false; searchCursor = null
                    keyword = s.toString().trim(); cards.rows.clear(); cards.refresh()
                    retryButton?.let { content.removeView(it) }; retryButton = null; showStatus("", false)
                    searchSubmitted = false
                }
                // long: 未提交时按输入展示联想；提交后不再覆盖结果网格。
                val text = s?.toString()?.trim().orEmpty()
                if (text.isEmpty() || searchSubmitted) clearSuggestions() else requestSuggestions(text)
            }
        })
        val suggestions = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
        }
        val chips = row().apply { setPadding(dp(4), 0, dp(4), dp(4)) }
        suggestions.addView(chips)
        suggestionRow = suggestions
        suggestionBox = chips
        suggestionAction = { suggestion ->
            input.setText(suggestion.name)
            input.setSelection(suggestion.name.length)
            clearSuggestions()
            submit()
        }
        content.addView(bar)
        content.addView(suggestions)
        attachGrid(); input.requestFocus()
        searchSubmitted = keyword.isNotEmpty()
        if (snapshot != null) {
            cards.rows.addAll(snapshot.rows)
            searchCursor = snapshot.searchCursor
            focusKey = snapshot.focusKey
            searchSubmitted = snapshot.searchSubmitted
            cards.refresh(focus = true)
        } else if (keyword.isNotEmpty()) page(null)
    }
    private fun requestSuggestions(query: String) {
        if (query.isEmpty() || query.length > 100) {
            clearSuggestions()
            return
        }
        if (query == suggestionQuery && suggestionRow?.visibility == View.VISIBLE) return
        suggestionQuery = query
        suggestionCancellation?.cancel()
        suggestionCancellation = null
        mainHandler.removeCallbacks(suggestionDebounce)
        suggestionRow?.visibility = View.GONE
        suggestionBox?.removeAllViews()
        // long: 电视端与手机一致做 250ms 防抖，避免逐字触发联想接口。
        mainHandler.postDelayed(suggestionDebounce, 250)
    }

    private fun fetchSuggestions() {
        val query = suggestionQuery
        if (query.isEmpty()) return
        val cancellation = TaskCancellation()
        suggestionCancellation = cancellation
        executor.submit {
            val items = runCatching { suggestionsLoader(query, cancellation) }.getOrElse { emptyList() }
            runOnUiThread {
                if (isDestroyed || isFinishing || cancellation.isCancelled ||
                    suggestionCancellation !== cancellation) return@runOnUiThread
                if (screen != "search" || suggestionQuery != query) return@runOnUiThread
                renderSuggestions(items)
            }
        }
    }

    private fun renderSuggestions(items: List<SearchSuggestion>) {
        val box = suggestionBox ?: return
        val row = suggestionRow ?: return
        box.removeAllViews()
        if (items.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        items.forEach { suggestion ->
            box.addView(button(suggestion.name) { suggestionAction?.invoke(suggestion) }.apply {
                contentDescription = "${suggestion.label}：${suggestion.name}"
            })
        }
        row.visibility = View.VISIBLE
    }

    private fun clearSuggestions() {
        mainHandler.removeCallbacks(suggestionDebounce)
        suggestionCancellation?.cancel()
        suggestionCancellation = null
        suggestionQuery = ""
        suggestionRow?.visibility = View.GONE
        suggestionBox?.removeAllViews()
    }

    private fun showHistory() {
        reset("history"); attachGrid()
        HistoryStore.list(this).forEach { h -> cards.rows += Card(h.id, h.title, h.cover, "看到第${h.episode}集", { play(h.id, h.title, h.episodes, h.cover, 0) }) }
        cards.refresh(focus = true); showStatus(if (cards.rows.isEmpty()) "暂无观看记录" else "确认键继续观看")
    }
    private fun showSettings() {
        reset("settings")
        val options = column()
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(options) }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -1))
        fun option(view: View) = options.addView(view)
        option(button("自动连播：${if (AppSettings.autoNext(this)) "开" else "关"}") { AppSettings.setAutoNext(this, !AppSettings.autoNext(this)); showSettings() })
        option(button("下一集预取：${if (AppSettings.prefetchNext(this)) "开" else "关"}") { AppSettings.setPrefetchNext(this, !AppSettings.prefetchNext(this)); showSettings() })
        option(button("播放倍速：${AppSettings.speed(this)}×") {
            val values = listOf(1f, 1.25f, 1.5f, 2f)
            choose("播放倍速", values.map { "$it×" }) { AppSettings.setSpeed(this, values[it]); showSettings() }
        })
        option(button("缓存上限：${com.duanju.player.core.VideoCache.format(com.duanju.player.core.VideoCache.mbToBytes(AppSettings.cacheLimitMb(this)))}") {
            val limits = listOf(256, 512, 1024, 2048, 4096)
            choose("缓存上限", limits.map { com.duanju.player.core.VideoCache.format(com.duanju.player.core.VideoCache.mbToBytes(it)) }) { i ->
                AppSettings.setCacheLimitMb(this, limits[i]); showSettings()
            }
        })
        option(button("清理播放缓存") {
            request({ com.duanju.player.core.VideoCache.clear(applicationContext) }, { bytes -> showStatus("已清理 ${com.duanju.player.core.VideoCache.format(bytes)}") }, { showSettings() })
        })
        option(text("v${BuildConfig.VERSION_NAME} · 方向键移动，确认键选择，返回键返回", 18))
        options.getChildAt(0)?.requestFocus()
    }
    private fun showDetail(id: String) = showDetail(id, screen)
    private fun showDetail(id: String, returnScreen: String) {
        detailTargetId = id
        detailReturnScreen = returnScreen
        reset("detail")
        request({ detailLoader(id, it) }, { detail ->
            activeDetail = detail
            content.addView(text(detail.title, 28))
            content.addView(text(detail.intro, 17).apply { maxLines = 3 })
            val actions = row()
            val resume = button("继续观看") { play(detail.id, detail.title, detail.episodes, detail.cover.orEmpty(), 0) }
            actions.addView(resume)
            val first = detail.list.firstOrNull { !it.disabled }
            if (first != null) actions.addView(button("从第${first.index}集播放") { play(detail.id, detail.title, detail.episodes, detail.cover.orEmpty(), first.index) })
            actions.addView(button("查看系列") { showSeasons(detail) })
            content.addView(actions)
            grid.layoutManager = GridLayoutManager(this, 8); attachGrid()
            detail.list.forEach { ep -> cards.rows += Card("ep${ep.index}", "${ep.index}", null, if (ep.disabled) "不可播放" else "", {
                if (!ep.disabled) play(detail.id, detail.title, maxOf(detail.episodes, ep.index), detail.cover.orEmpty(), ep.index)
            }, compact = true) }
            cards.refresh(); showStatus("选集 · 确认键播放")
            resume.post { if (resume.isAttachedToWindow) resume.requestFocus() }
        }, { showDetail(id) })
    }
    private fun showSeasons(detail: DirectClient.SeriesDetail) {
        reset("seasons")
        seriesOwner = detail.id
        request({ seasonsLoader(detail, it) }, { list ->
            content.addView(text("${detail.title} · 系列", 26)); attachGrid()
            list.forEach { s -> cards.rows += Card(s.id, s.title, s.cover, if (s.playable) "${s.episodes}集" else "未上线", { if (s.playable) showDetail(s.id) }) }
            cards.refresh(focus = true); showStatus(if (list.size <= 1) "暂无其它季" else "确认键打开该季")
        }, { showSeasons(detail) })
    }
    private fun restoreSeasonList(id: String) {
        reset("seasons")
        seriesOwner = id
        request({ detailLoader(id, it) }, { showSeasons(it) }, { restoreSeasonList(id) })
    }
    private fun captureBrowse() {
        browseSnapshot = BrowseSnapshot(screen, cards.rows.toList(), rankingCursor, searchCursor, keyword,
            focusKey, searchSubmitted)
    }
    private fun restoreBrowse() {
        val snapshot = browseSnapshot
        if (snapshot == null) {
            if (browseScreen == "search") showSearch() else showRanking()
        } else if (snapshot.screen == "search") showSearch(snapshot) else showRanking(snapshot)
    }
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun play(id: String, title: String, count: Int, cover: String, episode: Int) {
        startActivity(Intent(this, PlayerActivity::class.java).putExtra("dramaId", id).putExtra("title", title)
            .putExtra("episodes", count).putExtra("cover", cover).putExtra("startEpisode", episode).putExtra(TvMode.EXTRA, true))
    }
    private fun choose(title: String, choices: List<String>, action: (Int) -> Unit) {
        if (choices.isEmpty()) return
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title).setItems(choices.toTypedArray()) { _, i -> action(i) }.setNegativeButton("取消", null).show()
    }
    private fun showMessage(title: String, message: String) = androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("确定", null).show()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun text(value: String, size: Int) = TextView(this).apply { text = value; textSize = size.toFloat(); setTextColor(Color.WHITE); setPadding(dp(8), dp(6), dp(8), dp(6)) }
    private fun button(value: String, action: () -> Unit) = androidx.appcompat.widget.AppCompatButton(this).apply {
        text = value; textSize = 18f; setTextColor(Color.WHITE); isAllCaps = false; isFocusable = true; isFocusableInTouchMode = true
        background = getDrawable(R.drawable.bg_tv_focus); minHeight = dp(52); setPadding(dp(16), dp(8), dp(16), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, dp(56)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        setOnClickListener { action() }
    }
    private fun refreshButton(action: () -> Unit) = android.widget.ImageButton(this).apply {
        contentDescription = "刷新当前榜单"
        isFocusable = true; isFocusableInTouchMode = true
        background = getDrawable(R.drawable.bg_tv_focus)
        setImageResource(R.drawable.ic_refresh)
        imageTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(dp(64), dp(56)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        setOnClickListener { action() }
    }
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private data class Card(val key: String, val title: String, val cover: String?, val meta: String, val click: () -> Unit, val compact: Boolean = false)
    private data class BrowseSnapshot(
        val screen: String,
        val rows: List<Card>,
        val rankingCursor: RankingCursor?,
        val searchCursor: SearchCursor?,
        val keyword: String,
        val focusKey: String?,
        val searchSubmitted: Boolean
    )
    private inner class Cards : RecyclerView.Adapter<Cards.Holder>() {
        val rows = ArrayList<Card>()
        inner class Holder(val box: LinearLayout, val image: ImageView, val title: TextView, val meta: TextView) : RecyclerView.ViewHolder(box)
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val box = column().apply { isFocusable = true; isFocusableInTouchMode = true; isClickable = true; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                background = getDrawable(R.drawable.bg_tv_focus); setPadding(dp(8), dp(8), dp(8), dp(8))
                layoutParams = RecyclerView.LayoutParams(-1, -2).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) } }
            val image = TvPosterView(this@TvActivity)
            val title = text("", 19).apply { maxLines = 2 }
            val meta = text("", 15).apply { maxLines = 1; setTextColor(Color.LTGRAY) }
            box.addView(image, LinearLayout.LayoutParams(-1, -2)); box.addView(title); box.addView(meta)
            return Holder(box, image, title, meta)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = rows[position]
            holder.title.text = item.title; holder.meta.text = item.meta
            holder.meta.visibility = if (item.meta.isBlank()) View.GONE else View.VISIBLE
            holder.image.visibility = if (item.compact || item.cover.isNullOrBlank()) View.GONE else View.VISIBLE
            BitmapLoader.load(item.cover, holder.image)
            holder.box.contentDescription = "${item.title} ${item.meta}"
            holder.box.setOnClickListener { item.click() }
            holder.box.setOnFocusChangeListener { v, focused -> v.scaleX = if (focused) 1.03f else 1f; v.scaleY = if (focused) 1.03f else 1f }
        }
        override fun getItemCount() = rows.size
        fun refresh(focus: Boolean = false) {
            notifyDataSetChanged()
            if (focus) {
                val target = rows.indexOfFirst { it.key == focusKey }.coerceAtLeast(0)
                grid.scrollToPosition(target)
                grid.post { grid.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus() }
            }
        }
    }
    override fun onResume() { super.onResume(); if (::content.isInitialized && screen == "history") showHistory() }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen); outState.putString("keyword", keyword); outState.putString("detailTarget", detailTargetId)
        outState.putString("seriesOwner", seriesOwner); outState.putString("detailReturnScreen", detailReturnScreen)
        outState.putString("browseScreen", browseScreen); outState.putString("category", selection.category)
        outState.putString("board", selection.board); outState.putString("filter", selection.panelFilter)
    }
    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        suggestionCancellation?.cancel()
        task.cancel(); executor.shutdownNow(); super.onDestroy()
    }
}
