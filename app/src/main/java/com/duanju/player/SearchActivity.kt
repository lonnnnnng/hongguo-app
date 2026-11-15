package com.duanju.player

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.NewApiClient
import com.duanju.player.core.nativeapi.SearchCursor
import com.duanju.player.core.nativeapi.SearchEntry
import com.duanju.player.core.nativeapi.SearchPage
import com.duanju.player.core.nativeapi.SearchSuggestion
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 搜索页：空态展示搜索历史（本地最近 10 条），结果以列表展示。
 * 只搜短剧/漫剧，不搜电影、听书、小说。
 */
class SearchActivity : AppCompatActivity() {

    private lateinit var input: EditText
    private lateinit var clearButton: ImageButton
    private lateinit var loadingView: ProgressBar
    private lateinit var emptyView: TextView
    private lateinit var retryButton: View
    private lateinit var resultList: RecyclerView
    private lateinit var suggest: View
    private lateinit var historyBox: com.google.android.flexbox.FlexboxLayout
    private lateinit var historyClear: TextView
    private lateinit var historyEmpty: TextView
    private lateinit var adapter: SearchResultAdapter
    private lateinit var feedback: TextView
    private lateinit var suggestionList: RecyclerView
    private lateinit var suggestionAdapter: SearchSuggestionAdapter

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var searching = false
    private var searchCancellation: TaskCancellation? = null
    private var searchFuture: Future<*>? = null
    private var searchKeyword = ""
    private var submitted = false
    private var nextCursor: SearchCursor? = null
    private var restartRequired = false
    private var automaticPagingPaused = false
    private var suggestionCancellation: TaskCancellation? = null
    private var suggestionFuture: Future<*>? = null
    private var suggestionQuery = ""
    private val suggestionDebounce = Runnable { fetchSuggestions(suggestionQuery) }
    internal var searchPage: (String, SearchCursor?, TaskCancellation) -> SearchPage = { keyword, cursor, cancellation ->
        NewApiClient.searchPage(keyword, cursor, cancellation)
    }
    internal var suggestionsLoader: (String, TaskCancellation) -> List<SearchSuggestion> = { keyword, cancellation ->
        NewApiClient.suggestions(keyword, cancellation)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)

        input = findViewById(R.id.search_input)
        clearButton = findViewById(R.id.search_clear)
        loadingView = findViewById(R.id.search_loading)
        emptyView = findViewById(R.id.search_empty)
        retryButton = findViewById(R.id.search_retry)
        retryButton.setOnClickListener { search() }
        resultList = findViewById(R.id.search_list)
        feedback = findViewById(R.id.search_feedback)
        feedback.setOnClickListener { if (restartRequired) search() else loadMore() }
        suggest = findViewById(R.id.search_suggest)
        suggestionList = findViewById(R.id.search_suggestion_list)
        suggestionAdapter = SearchSuggestionAdapter { suggestion ->
            input.setText(suggestion.name)
            input.setSelection(suggestion.name.length)
            hideSuggestions()
            search()
        }
        suggestionList.layoutManager = LinearLayoutManager(this)
        suggestionList.adapter = suggestionAdapter
        historyBox = findViewById(R.id.history_words)
        historyClear = findViewById(R.id.history_clear)
        historyEmpty = findViewById(R.id.history_empty)

        adapter = SearchResultAdapter { openDetail(it) }
        resultList.layoutManager = LinearLayoutManager(this)
        resultList.adapter = adapter
        resultList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val layout = recyclerView.layoutManager as LinearLayoutManager
                if (dy > 0 && !automaticPagingPaused && layout.findLastVisibleItemPosition() >= adapter.itemCount - 3)
                    loadMore()
            }
        })

        findViewById<ImageButton>(R.id.search_back).setOnClickListener { finish() }
        findViewById<Button>(R.id.search_go).setOnClickListener { search() }
        clearButton.setOnClickListener {
            input.setText("")
            showKeyboard()
        }
        historyClear.setOnClickListener {
            SearchHistoryStore.clear(this)
            renderHistory()
        }

        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val empty = s.isNullOrEmpty()
                clearButton.visibility = if (empty) View.GONE else View.VISIBLE
                // long: 修改关键词即使尚未提交，也不能让旧关键词的回复重新填回结果列表。
                if (s.toString().trim() != searchKeyword) {
                    submitted = false
                    searchCancellation?.cancel()
                    searchFuture?.cancel(true)
                    searching = false
                    nextCursor = null
                    restartRequired = false
                    automaticPagingPaused = false
                    feedback.visibility = View.GONE
                    loadingView.visibility = View.GONE
                    adapter.submit(emptyList())
                    resultList.visibility = View.GONE
                    emptyView.visibility = View.GONE
                    retryButton.visibility = View.GONE
                    suggest.visibility = View.VISIBLE
                }
                // long: 只有正在编辑的关键词才请求联想；已提交的结果页不叠加下拉面板。
                val text = s?.toString()?.trim().orEmpty()
                if (text.isEmpty() || (submitted && text == searchKeyword)) hideSuggestions() else requestSuggestions(text)
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                search()
                true
            } else {
                false
            }
        }
        renderHistory()
        input.setText(savedInstanceState?.getString("query") ?: intent.getStringExtra("query").orEmpty())
        input.setSelection(input.length())
        // long: 换肤重建后恢复已提交的搜索，而不是带着旧关键词退回历史并弹出键盘。
        if (savedInstanceState?.getBoolean("submitted") == true ||
            (savedInstanceState == null && input.text.isNotBlank())) search() else showKeyboard()
    }

    private fun renderHistory() {
        val history = SearchHistoryStore.load(this)
        historyBox.removeAllViews()
        historyClear.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
        historyEmpty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
        history.take(10).forEach { word -> historyBox.addView(wordRow(word)) }
    }

    private fun wordRow(word: String): View {
        val view = LayoutInflater.from(this).inflate(R.layout.item_search_history_word, historyBox, false)
        (view.layoutParams as? com.google.android.flexbox.FlexboxLayout.LayoutParams)
            ?.setMargins(0, 0, dp(9), dp(9))
        view.findViewById<TextView>(R.id.word).text = word
        view.contentDescription = "搜索：$word"
        view.setOnClickListener {
            input.setText(word)
            input.setSelection(word.length)
            search()
        }
        return view
    }

    private fun search() {
        val keyword = input.text.toString().trim()
        if (keyword.isEmpty() || (searching && searchKeyword == keyword)) return
        if (keyword.length > 100) {
            input.error = "关键词最多100个字"
            return
        }
        hideSuggestions()
        searchCancellation?.cancel()
        searchFuture?.cancel(true)
        searchKeyword = keyword
        submitted = true
        nextCursor = null
        restartRequired = false
        automaticPagingPaused = false
        adapter.submit(emptyList())
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        SearchHistoryStore.add(this, keyword)
        renderHistory()
        loadingView.visibility = View.VISIBLE
        suggest.visibility = View.GONE
        emptyView.visibility = View.GONE
        retryButton.visibility = View.GONE
        resultList.visibility = View.GONE
        feedback.visibility = View.GONE
        loadPage(null)
    }

    internal fun loadMore() {
        if (searching || !submitted || restartRequired || input.text.toString().trim() != searchKeyword) return
        val cursor = nextCursor ?: return
        loadPage(cursor)
    }

    private fun loadPage(cursor: SearchCursor?) {
        val keyword = searchKeyword
        val cancellation = TaskCancellation()
        searchCancellation = cancellation
        searching = true
        if (cursor != null) showFeedback("正在加载更多…", false)
        searchFuture = executor.submit {
            try {
                val page = searchPage(keyword, cursor, cancellation)
                main.post {
                    if (!acceptsSearch(keyword, cancellation)) return@post
                    searching = false
                    loadingView.visibility = View.GONE
                    val added = if (cursor == null) {
                        adapter.submit(page.items)
                        adapter.itemCount
                    } else adapter.append(page.items)
                    nextCursor = page.next
                    restartRequired = page.restartRequired
                    // long: 过滤后空页或全重复页并不等于末页，停止自动连取但保留手动继续，避免请求空转。
                    automaticPagingPaused = added == 0
                    if (adapter.itemCount == 0) {
                        resultList.visibility = View.GONE
                        emptyView.text = if (nextCursor != null) "本页暂无短剧，可继续加载" else "没有找到相关短剧"
                        emptyView.visibility = View.VISIBLE
                    } else {
                        resultList.visibility = View.VISIBLE
                        emptyView.visibility = View.GONE
                        if (cursor == null) resultList.scrollToPosition(0)
                    }
                    when {
                        restartRequired -> showFeedback("搜索状态已变化，点击重新搜索", true)
                        nextCursor != null -> showFeedback(if (added == 0) "本页没有新增短剧，点击继续加载" else "上滑或点击加载更多", true)
                        adapter.itemCount > 0 -> showFeedback("已显示全部结果", false)
                        else -> feedback.visibility = View.GONE
                    }
                }
            } catch (e: Exception) {
                android.util.Log.d("SearchActivity", "搜索失败", e)
                main.post {
                    if (!acceptsSearch(keyword, cancellation)) return@post
                    searching = false
                    loadingView.visibility = View.GONE
                    if (cursor == null) {
                        resultList.visibility = View.GONE
                        emptyView.text = "搜索暂时不可用，请重试"
                        emptyView.visibility = View.VISIBLE
                        retryButton.visibility = View.VISIBLE
                    } else {
                        // long: 续页失败保留已读内容和失败游标；业务/结构变化从首屏恢复，网络失败可重试同页。
                        automaticPagingPaused = true
                        restartRequired = e is NewApiClient.ApiException && e.kind in setOf(
                            NewApiClient.ApiException.Kind.BUSINESS, NewApiClient.ApiException.Kind.STRUCTURE)
                        showFeedback(if (restartRequired) "暂时无法继续，点击重新搜索" else "加载失败，点击重试", true)
                    }
                }
            }
        }
    }

    private fun requestSuggestions(keyword: String) {
        if (keyword.isEmpty() || keyword.length > 100) {
            hideSuggestions()
            return
        }
        if (keyword == suggestionQuery && suggestionList.visibility == View.VISIBLE) return
        suggestionQuery = keyword
        suggestionCancellation?.cancel()
        suggestionFuture?.cancel(true)
        suggestionCancellation = null
        main.removeCallbacks(suggestionDebounce)
        // long: 新关键词尚未返回前，旧词条不能覆盖用户刚输入的搜索意图。
        suggestionAdapter.submit(emptyList())
        suggestionList.visibility = View.GONE
        // long: 输入防抖 250ms，避免每个按键都打一次联想接口。
        main.postDelayed(suggestionDebounce, 250)
    }

    private fun fetchSuggestions(keyword: String) {
        if (keyword.isEmpty()) return
        val cancellation = TaskCancellation()
        suggestionCancellation = cancellation
        suggestionFuture = executor.submit {
            val items = try {
                suggestionsLoader(keyword, cancellation)
            } catch (e: Exception) {
                // long: 联想失败静默处理，不影响用户继续输入或提交搜索。
                android.util.Log.d("SearchActivity", "联想失败", e)
                emptyList()
            }
            main.post {
                if (isFinishing || isDestroyed || cancellation.isCancelled ||
                    suggestionCancellation !== cancellation) return@post
                if (input.text.toString().trim() != keyword || submitted) return@post
                if (items.isEmpty()) {
                    hideSuggestions()
                } else {
                    suggestionAdapter.submit(items)
                    suggestionList.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun hideSuggestions() {
        main.removeCallbacks(suggestionDebounce)
        suggestionCancellation?.cancel()
        suggestionFuture?.cancel(true)
        suggestionCancellation = null
        suggestionQuery = ""
        suggestionAdapter.submit(emptyList())
        suggestionList.visibility = View.GONE
    }

    private fun showFeedback(text: String, actionable: Boolean) {
        feedback.text = text
        feedback.visibility = View.VISIBLE
        feedback.isClickable = actionable
        feedback.isFocusable = actionable
        feedback.isEnabled = actionable
    }

    private fun acceptsSearch(keyword: String, cancellation: TaskCancellation): Boolean =
        !isFinishing && !isDestroyed && !cancellation.isCancelled &&
            searchCancellation === cancellation && input.text.toString().trim() == keyword

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showKeyboard() {
        input.requestFocus()
        input.post {
            if (!isFinishing && !isDestroyed) (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("query", input.text.toString())
        outState.putBoolean("submitted", submitted)
    }

    private fun openDetail(entry: SearchEntry) {
        if (!entry.playable) return
        val drama = entry.drama
        startActivity(
            Intent(this, DetailActivity::class.java)
                .putExtra("dramaId", drama.id)
                .putExtra("title", drama.title)
                .putExtra("episodes", drama.episodes)
                .putExtra("cover", drama.cover.orEmpty())
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        hideSuggestions()
        searchCancellation?.cancel()
        searchFuture?.cancel(true)
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }
}
