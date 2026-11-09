package com.duanju.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.duanju.player.core.DirectClient
import com.duanju.player.core.nativeapi.NewApiClient
import com.duanju.player.core.TaskCancellation
import java.util.concurrent.Executors

/** long: 榜单使用独立接口和游标，避免把榜单页码混进首页推荐流状态。 */
class RankingFragment : Fragment() {
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var grid: RecyclerView
    private lateinit var adapter: HomeAdapter
    private lateinit var loading: ProgressBar
    private lateinit var feedback: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var offset = 0
    private var hasMore = true
    private var isLoading = false
    private var failedOffset: Int? = null
    private var requestCancellation: TaskCancellation? = null
    private var requestFuture: java.util.concurrent.Future<*>? = null

    internal var pageLoader: (Context, Int, TaskCancellation) -> DirectClient.HomePage = { context, pageOffset, task ->
        val (deviceId, installId) = DirectClient.identity(context)
        NewApiClient.ranking(pageOffset, deviceId, installId, task)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_ranking, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        swipe = view.findViewById(R.id.ranking_swipe)
        grid = view.findViewById(R.id.ranking_grid)
        loading = view.findViewById(R.id.ranking_loading)
        feedback = view.findViewById(R.id.ranking_feedback)
        adapter = HomeAdapter(::openDetail).apply { setShowRank(true) }
        val columns = if (resources.configuration.screenWidthDp < 360 || resources.configuration.fontScale > 1.2f) 2 else 3
        val layoutManager = GridLayoutManager(requireContext(), columns)
        grid.layoutManager = layoutManager
        grid.adapter = adapter
        swipe.setColorSchemeResources(R.color.accent)
        swipe.setOnRefreshListener { load(0) }
        feedback.setOnClickListener {
            val retry = failedOffset
            if (retry != null) load(retry)
        }
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && hasMore && !isLoading && failedOffset == null && !recyclerView.canScrollVertically(1)) {
                    load(offset)
                }
            }
        })
        load(0)
    }

    private fun load(requestOffset: Int) {
        if (isLoading || !isAdded) return
        val owner = view ?: return
        val task = TaskCancellation()
        requestCancellation = task
        isLoading = true
        failedOffset = null
        feedback.visibility = View.GONE
        loading.visibility = if (requestOffset == 0 && adapter.itemCount == 0) View.VISIBLE else View.GONE
        if (requestOffset > 0) {
            feedback.text = "正在加载更多…"
            feedback.visibility = View.VISIBLE
            feedback.isClickable = false
        }
        val context = requireContext().applicationContext
        requestFuture = executor.submit {
            val result = runCatching { pageLoader(context, requestOffset, task) }
            main.post {
                if (!isAdded || view !== owner || task.isCancelled) return@post
                isLoading = false
                swipe.isRefreshing = false
                loading.visibility = View.GONE
                result.onSuccess { page ->
                    if (requestOffset == 0) adapter.submit(page.items) else adapter.append(page.items)
                    offset = page.nextOffset
                    hasMore = page.hasMore
                    if (adapter.itemCount == 0) {
                        feedback.text = "榜单暂时没有内容"
                        feedback.visibility = View.VISIBLE
                        feedback.isClickable = false
                    } else if (hasMore) {
                        feedback.text = "上滑加载更多"
                        feedback.visibility = View.VISIBLE
                        feedback.isClickable = false
                    } else {
                        feedback.visibility = View.GONE
                    }
                }.onFailure { error ->
                    failedOffset = requestOffset
                    feedback.text = if (adapter.itemCount == 0) "加载失败，点击重试" else "加载更多失败，点击重试"
                    feedback.isClickable = true
                    feedback.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun openDetail(drama: DirectClient.HomeDrama) {
        startActivity(Intent(requireContext(), DetailActivity::class.java)
            .putExtra("dramaId", drama.id)
            .putExtra("title", drama.title)
            .putExtra("episodes", drama.episodes)
            .putExtra("cover", drama.cover.orEmpty()))
    }

    override fun onDestroyView() {
        // long: Tab 重建时旧视图的请求不能占用新视图的 loading，也不能覆盖它的榜单。
        requestCancellation?.cancel()
        requestFuture?.cancel(true)
        isLoading = false
        super.onDestroyView()
        loading.visibility = View.GONE
    }

    override fun onDestroy() {
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
