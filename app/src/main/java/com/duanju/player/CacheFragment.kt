package com.duanju.player

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.cache.*
import com.duanju.player.core.VideoCache
import com.duanju.player.playback.EpisodeCacheService
import com.google.android.material.button.MaterialButton
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** long: 一部剧一张卡片，操作始终作用于整部剧；保留本地读取、续传和播放保护。 */
class CacheFragment : Fragment() {
    private val main = Handler(Looper.getMainLooper())
    private val reader = Executors.newSingleThreadExecutor()
    private var snapshot = CacheSnapshot(emptyList(), 0, 0)
    private var recoveryRequested = false
    private var loading = false
    private var generation = 0
    private var locatedSeries = false
    private lateinit var summary: TextView
    private lateinit var list: RecyclerView
    private lateinit var empty: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptyHint: TextView
    private val adapter = CacheAdapter()
    private val refresh = object : Runnable {
        override fun run() {
            load()
            if (isResumed && !isHidden) main.postDelayed(this, 1000)
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        locatedSeries = state?.getBoolean("located_series") ?: false
        val standalone = arguments?.getBoolean("standalone") == true
        val root = inflater.inflate(R.layout.fragment_cache, container, false)
        summary = root.findViewById(R.id.cache_summary)
        if (standalone) {
            root.findViewById<View>(R.id.cache_heading).visibility = View.GONE
            root.findViewById<TopBar>(R.id.cache_top_bar).apply {
                visibility = View.VISIBLE
                setTitle("缓存管理")
                setOnBackClickListener { requireActivity().finish() }
            }
            summary.setPadding(summary.paddingLeft, dp(8), summary.paddingRight, summary.paddingBottom)
        }
        list = root.findViewById<RecyclerView>(R.id.cache_list).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@CacheFragment.adapter
            if (standalone) setPadding(paddingLeft, paddingTop, paddingRight, dp(20))
            itemAnimator = null
        }
        empty = root.findViewById(R.id.cache_empty)
        emptyTitle = root.findViewById(R.id.cache_empty_title)
        emptyHint = root.findViewById(R.id.cache_empty_hint)
        return root
    }

    override fun onResume() { super.onResume(); main.removeCallbacks(refresh); main.post(refresh) }
    override fun onPause() { main.removeCallbacks(refresh); super.onPause() }
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        main.removeCallbacks(refresh)
        if (!hidden && isResumed) main.post(refresh)
    }
    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("located_series", locatedSeries)
    }
    override fun onDestroyView() {
        generation++
        loading = false
        main.removeCallbacksAndMessages(null)
        super.onDestroyView()
    }
    override fun onDestroy() { reader.shutdown(); super.onDestroy() }

    private fun load() {
        val context = context?.applicationContext ?: return
        if (loading || view == null) return
        loading = true
        val owner = generation
        reader.execute {
            val result = runCatching { CacheStore.get(context).scan() }
            main.post {
                if (view == null || generation != owner) return@post
                loading = false
                result.onSuccess {
                    snapshot = it
                    if (!recoveryRequested && isResumed && !isHidden && it.series.any { series -> series.active } && !EpisodeCacheService.running) {
                        recoveryRequested = true
                        runCatching { EpisodeCacheService.command(requireContext(), null) }.onFailure { recoveryRequested = false }
                    }
                    render()
                }.onFailure {
                    emptyTitle.text = "暂时无法读取缓存，请稍后重试"
                    emptyHint.visibility = View.GONE
                    empty.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun render() {
        summary.text = "${snapshot.series.size} 部剧 · 已占用 ${VideoCache.formatSize(snapshot.used)} · 可用 ${VideoCache.formatSize(snapshot.available)}"
        adapter.submit(snapshot.series)
        emptyTitle.text = "暂无缓存"
        emptyHint.visibility = View.VISIBLE
        empty.visibility = if (snapshot.series.isEmpty()) View.VISIBLE else View.GONE
        // long: 详情入口只定位当前剧，不再打开分集管理；后续进度刷新不重置滚动位置。
        if (!locatedSeries) {
            val target = arguments?.getString("series")
            val position = snapshot.series.indexOfFirst { it.id == target }
            if (position >= 0) { list.scrollToPosition(position); locatedSeries = true }
        }
    }

    private fun command(action: String, series: CacheSeries) {
        runCatching { EpisodeCacheService.command(requireContext(), action, series.id) }
            .onFailure { toast("操作暂未执行，请重试") }
        main.postDelayed({ load() }, 250)
    }

    private fun confirmDelete(series: CacheSeries) {
        AppDialog.Builder(requireContext()).setTitle("删除整部剧缓存").setIcon(R.drawable.ic_delete)
            .setMessage("删除《${series.title}》的全部缓存和下载任务？\n已缓存 ${series.complete} 集，约释放 ${VideoCache.formatSize(series.bytes)}。正在使用的缓存会保留。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ -> command(EpisodeCacheService.DELETE, series) }
            .show()
    }

    private fun openDetail(series: CacheSeries) {
        val history = HistoryStore.list(requireContext()).firstOrNull { it.id.substringAfter(':') == series.id }
        // long: 卡片统一进入详情，由用户继续观看或选集；沿用历史入口恢复进度，不再直接起播。
        startActivity(Intent(requireContext(), DetailActivity::class.java)
            .putExtra("dramaId", history?.id ?: series.id)
            .putExtra("fromHistory", history != null)
            .putExtra("title", series.title).putExtra("cover", series.cover)
            .putExtra("episodes", maxOf(series.count, series.episodes.maxOfOrNull { it.number } ?: 0))
            .putExtra(TvMode.EXTRA, TvMode.enabled(requireActivity(), requireActivity().intent)))
    }

    private enum class Action(val label: String) {
        PAUSE("暂停"), RESUME("继续"), RETRY("重试"), COMPLETE(""), DELETING("正在删除")
    }
    private fun action(series: CacheSeries): Action = when {
        series.catalog == "deleting" || series.episodes.any { it.state == CacheState.DELETING } -> Action.DELETING
        series.active -> Action.PAUSE
        series.catalog == "paused" || series.episodes.any { it.state == CacheState.PAUSED } -> Action.RESUME
        series.catalog == "failed" || series.episodes.any { it.state == CacheState.FAILED } -> Action.RETRY
        else -> Action.COMPLETE
    }

    private fun cachedTime(timestamp: Long): String {
        if (timestamp <= 0) return "缓存时间未知"
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val cachedYear = Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.YEAR)
        val format = if (year == cachedYear) "MM-dd HH:mm" else "yyyy-MM-dd HH:mm"
        return "缓存于 ${SimpleDateFormat(format, Locale.getDefault()).format(Date(timestamp))}"
    }

    private inner class CacheAdapter : RecyclerView.Adapter<CacheHolder>() {
        private var rows = emptyList<CacheSeries>()
        fun submit(next: List<CacheSeries>) {
            val old = rows
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = old.size
                override fun getNewListSize() = next.size
                override fun areItemsTheSame(a: Int, b: Int) = old[a].id == next[b].id
                override fun areContentsTheSame(a: Int, b: Int) = old[a] == next[b]
            })
            rows = next
            diff.dispatchUpdatesTo(this)
        }
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) =
            CacheHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_cache, parent, false))
        override fun onBindViewHolder(holder: CacheHolder, position: Int) = holder.bind(rows[position])
    }

    private inner class CacheHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val name = view.findViewById<TextView>(R.id.cache_name)
        private val info = view.findViewById<TextView>(R.id.cache_info)
        private val status = view.findViewById<TextView>(R.id.cache_status)
        private val errorText = view.findViewById<TextView>(R.id.cache_error)
        private val cover = view.findViewById<ImageView>(R.id.cache_cover)
        private val progress = view.findViewById<ProgressBar>(R.id.cache_progress)
        private val primary = view.findViewById<MaterialButton>(R.id.cache_primary)
        private val remove = view.findViewById<ImageButton>(R.id.cache_remove)
        fun bind(series: CacheSeries) {
            if (cover.tag != series.cover) { cover.tag = series.cover; BitmapLoader.load(series.cover, cover) }
            name.text = series.title
            info.text = "已缓存 ${series.complete}/${maxOf(series.count, series.episodes.size)} 集 · ${VideoCache.formatSize(series.bytes)}"
            val current = action(series)
            val error = series.error.ifBlank { series.episodes.firstOrNull { it.error.isNotBlank() }?.error.orEmpty() }
            status.text = (when (current) {
                Action.DELETING -> "正在删除"
                Action.COMPLETE -> cachedTime(series.lastCachedAt)
                else -> series.label
            }) +
                (if (series.active && series.speed > 0) " · ${VideoCache.formatSize(series.speed)}/s" else "")
            errorText.text = error
            errorText.visibility = if (error.isBlank()) View.GONE else View.VISIBLE
            progress.visibility = if (series.hasTask) View.VISIBLE else View.GONE
            progress.isIndeterminate = series.catalog in listOf("queued", "loading") && series.episodes.isEmpty()
            progress.progress = (series.fraction * 1000).toInt()
            itemView.setOnClickListener { openDetail(series) }
            primary.text = current.label
            primary.visibility = if (current in listOf(Action.COMPLETE, Action.DELETING)) View.GONE else View.VISIBLE
            primary.contentDescription = "${current.label}《${series.title}》"
            primary.setOnClickListener {
                when (current) {
                    Action.PAUSE -> command(EpisodeCacheService.PAUSE, series)
                    Action.RESUME -> command(EpisodeCacheService.RESUME, series)
                    Action.RETRY -> command(EpisodeCacheService.RETRY, series)
                    Action.COMPLETE, Action.DELETING -> Unit
                }
            }
            remove.isEnabled = current != Action.DELETING
            remove.alpha = if (remove.isEnabled) 1f else 0.5f
            remove.contentDescription = "删除《${series.title}》的缓存"
            remove.setOnClickListener { confirmDelete(series) }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
}
