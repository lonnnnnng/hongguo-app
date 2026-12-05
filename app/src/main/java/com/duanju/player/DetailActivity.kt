package com.duanju.player

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.duanju.player.core.DirectClient
import com.duanju.player.core.SeriesAggregator
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.NewApiClient
import com.duanju.player.playback.EpisodeCacheService
import java.util.concurrent.Executors

/** 剧集详情页：封面 + 标签 + 播放按钮 + 简介 + 选集（红果风格）。 */
class DetailActivity : AppCompatActivity() {

    private lateinit var cover: ImageView
    private lateinit var title: TextView
    private lateinit var subtitles: com.google.android.flexbox.FlexboxLayout
    private lateinit var stats: com.google.android.flexbox.FlexboxLayout
    private lateinit var heat: TextView
    private lateinit var roles: TextView
    private lateinit var meta: TextView
    private lateinit var intro: TextView
    private lateinit var introToggle: TextView
    private var introExpanded = false
    private var introCollapsible = false
    private lateinit var playButton: Button
    private lateinit var cacheAllButton: Button
    private lateinit var episodeView: RecyclerView
    private lateinit var episodeAdapter: EpisodeNumberAdapter
    private lateinit var groupScroll: View
    private lateinit var groupsBox: LinearLayout
    private var activeGroup: IntRange? = null
    private lateinit var loading: ProgressBar
    private lateinit var errorBox: LinearLayout
    private lateinit var errorText: TextView
    private lateinit var scroll: View
    private lateinit var topBar: TopBar
    private lateinit var tabEpisodes: TextView
    private lateinit var tabEpisodesIndicator: View
    private lateinit var tabRelated: TextView
    private lateinit var tabRelatedIndicator: View
    private lateinit var relatedList: RecyclerView
    private lateinit var relatedStatus: TextView
    private lateinit var relatedAdapter: RelatedAdapter
    private var relatedLoaded = false
    private var relatedLoading = false
    private var relatedFailed = false
    private var relatedGeneration = 0L
    private var showingRelated = false
    private var relatedSeasons = emptyList<com.duanju.player.core.SeriesAggregator.Season>()

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var seriesId = ""
    private var seriesTitle = ""
    private var detail: DirectClient.SeriesDetail? = null
    internal var loadDetail: () -> DirectClient.SeriesDetail = {
        NewApiClient.detail(seriesId, detailCancellation)
    }
    internal var loadSeasons: (TaskCancellation) -> List<com.duanju.player.core.SeriesAggregator.Season> = { task ->
        NewApiClient.seasons(seriesId, detail, task)
    }
    // long: 上线时间来自网页详情，按季读取；测试可注入以避开真实网络。
    internal var loadSeasonDates: (List<String>, TaskCancellation, (String, String) -> Unit) -> Unit =
        { ids, task, onDate -> NewApiClient.seasonOnlineDates(ids, task, onDate) }
    private var persistedCacheTask = false
    private var cacheObserver: java.io.Closeable? = null
    internal var startCache: (String, String) -> Unit = { id, title -> EpisodeCacheService.start(this, id, title) }
    private var relatedThread: Thread? = null
    private var relatedCancellation = TaskCancellation()
    private var detailCancellation = TaskCancellation()
    private var datesThread: Thread? = null
    private var datesCancellation = TaskCancellation()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_detail)

        seriesId = intent.getStringExtra("dramaId").orEmpty()
        seriesTitle = intent.getStringExtra("title").orEmpty()

        cover = findViewById(R.id.detail_cover)
        title = findViewById(R.id.detail_title)
        subtitles = findViewById(R.id.detail_subtitles)
        stats = findViewById(R.id.detail_stats)
        heat = findViewById(R.id.detail_heat)
        roles = findViewById(R.id.detail_roles)
        meta = findViewById(R.id.detail_meta)
        intro = findViewById(R.id.detail_intro)
        introToggle = findViewById(R.id.detail_intro_toggle)
        introToggle.setOnClickListener { toggleIntro() }
        intro.setOnClickListener { if (introCollapsible) toggleIntro() }
        playButton = findViewById(R.id.detail_play)
        cacheAllButton = findViewById(R.id.detail_cache_all)
        cacheAllButton.setOnClickListener { cacheAllEpisodes() }
        episodeView = findViewById(R.id.detail_episodes)
        loading = findViewById(R.id.detail_loading)
        errorBox = findViewById(R.id.detail_error)
        errorText = findViewById(R.id.detail_error_text)
        scroll = findViewById(R.id.detail_scroll)

        topBar = findViewById<TopBar>(R.id.detail_top_bar).apply {
            setOnBackClickListener { finish() }
        }
        findViewById<Button>(R.id.detail_retry).setOnClickListener { load() }

        groupScroll = findViewById(R.id.detail_group_scroll)
        groupsBox = findViewById(R.id.detail_groups)

        episodeAdapter = EpisodeNumberAdapter { ep -> play(ep.index) }
        episodeView.layoutManager = GridLayoutManager(this, EpisodeGroups.columns(resources.configuration.screenWidthDp, resources.configuration.fontScale))
        episodeView.adapter = episodeAdapter

        tabEpisodes = findViewById(R.id.detail_tab_episodes)
        tabEpisodesIndicator = findViewById(R.id.detail_tab_episodes_indicator)
        tabRelated = findViewById(R.id.detail_tab_related)
        tabRelatedIndicator = findViewById(R.id.detail_tab_related_indicator)
        relatedList = findViewById(R.id.detail_related)
        relatedStatus = findViewById(R.id.detail_related_status)
        relatedStatus.setOnClickListener { if (!relatedLoaded && !relatedLoading) loadRelated() }
        relatedAdapter = RelatedAdapter(seriesId) { season -> openSeason(season) }
        relatedList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        relatedList.adapter = relatedAdapter
        tabEpisodes.setOnClickListener { showRelated(false) }
        tabRelated.setOnClickListener { showRelated(true) }

        if (seriesTitle.isNotEmpty()) {
            topBar.setTitle(seriesTitle)
            title.text = seriesTitle
        }
        playButton.setOnClickListener {
            val first = detail?.list?.firstOrNull { !it.disabled } ?: return@setOnClickListener
            play(if (resumeHistoryEpisode() != null) 0 else first.index)
        }
        load()
    }

    private fun load() {
        // long: 刷新和退出都要中断当前详情连接，避免离页请求继续占用线程直到超时。
        detailCancellation.cancel()
        val cancellation = TaskCancellation().also { detailCancellation = it }
        loading.visibility = View.VISIBLE
        errorBox.visibility = View.GONE
        scroll.visibility = View.INVISIBLE
        executor.execute {
            try {
                cancellation.check()
                val data = loadDetail()
                val hasTask = runCatching {
                    val store = com.duanju.player.cache.CacheStore.get(applicationContext)
                    store.remember(data.id,data.title,data.cover.orEmpty(),data.episodes)
                    store.series().any { it.id==data.id && (it.catalog!="ready" || it.episodes.any { ep->ep.manual }) }
                }.getOrDefault(false)
                cancellation.check()
                main.post {
                    if (isFinishing || isDestroyed || cancellation.isCancelled || detailCancellation !== cancellation) return@post
                    persistedCacheTask = hasTask
                    render(data)
                }
            } catch (e: Exception) {
                main.post {
                    if (isFinishing || isDestroyed || cancellation.isCancelled || detailCancellation !== cancellation) return@post
                    loading.visibility = View.GONE
                    errorText.text = e.message ?: "加载失败"
                    errorBox.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun render(data: DirectClient.SeriesDetail) {
        detail = data
        loading.visibility = View.GONE
        scroll.visibility = View.VISIBLE
        title.text = data.title
        topBar.setTitle(data.title)
        // long: 详情成功后自动加载系列，旧请求不能覆盖刷新后的目录。
        relatedCancellation.cancel()
        relatedThread?.interrupt()
        relatedLoaded = false
        relatedLoading = false
        relatedFailed = false
        relatedGeneration++
        loadRelated()
        updateRelatedTab()

        BitmapLoader.load(data.cover, cover)

        val chips = data.subTitles.ifEmpty { listOfNotNull(data.category.ifBlank { null }) }
        InfoBadges.render(subtitles, chips, data.label, neutral = true)
        heat.text = listOf(data.hotValue, data.score.takeIf(String::isNotBlank)?.let { "$it 分" }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ")
        heat.visibility = if (heat.text.isBlank()) View.GONE else View.VISIBLE
        heat.setCompoundDrawablesRelativeWithIntrinsicBounds(if (data.hotValue.isNotBlank()) R.drawable.ic_heat else 0, 0, 0, 0)
        // long: role 是剧中人物名，不标作演员；接口缺失时整行隐藏。
        roles.text = data.roles.takeIf(String::isNotBlank)?.let { "角色：${it.replace(",", " · ").replace("，", " · ")}" }.orEmpty()
        roles.visibility = if (roles.text.isBlank()) View.GONE else View.VISIBLE

        meta.text = buildList {
            add(data.episodeText.ifBlank { "${data.episodes}集" })
            if (data.playCount > 0) add("${HomeAdapter.formatCount(data.playCount)}播放")
            when (data.status) { 1 -> add("完结"); 0 -> add("连载中") }
        }.distinct().joinToString(" · ")
        InfoBadges.render(stats, data.stats)
        // long: 统计徽标紧跟热度；重绘时复用热度控件，不把它丢失或重复追加。
        stats.addView(heat, 0)
        if (heat.visibility == View.VISIBLE) stats.visibility = View.VISIBLE

        val introText = data.intro.trim()
        introExpanded = false
        introCollapsible = false
        introToggle.visibility = View.GONE
        if (introText.isNotEmpty()) {
            intro.visibility = View.VISIBLE
            intro.maxLines = Int.MAX_VALUE
            intro.text = introText
            // 布局完成后再判断是否超过 8 行，超过就折叠
            intro.post {
                if (intro.lineCount > 8) {
                    introCollapsible = true
                    intro.maxLines = 8
                    intro.ellipsize = android.text.TextUtils.TruncateAt.END
                    introToggle.visibility = View.VISIBLE
                }
            }
        } else {
            intro.visibility = View.GONE
        }

        renderGroups(data)
        renderPlayAction()
        renderCacheState()
    }

    /** 每 30 集一组，默认选中包含第 1 集可播放剧集的分组。 */
    private fun renderGroups(data: DirectClient.SeriesDetail) {
        groupsBox.removeAllViews()
        val ranges = EpisodeGroups.forIndices(data.list.map { it.index })
        if (ranges.size <= 1) {
            groupScroll.visibility = View.GONE
            episodeAdapter.submit(data.list)
            activeGroup = ranges.firstOrNull()
            return
        }
        groupScroll.visibility = if (showingRelated) View.GONE else View.VISIBLE
        val firstPlayable = data.list.firstOrNull { !it.disabled }?.index ?: 1
        val initial = ranges.firstOrNull { firstPlayable in it } ?: ranges.first()
        activeGroup = initial
        ranges.forEach { range ->
            val chip = layoutInflater.inflate(R.layout.item_group_chip, groupsBox, false) as TextView
            chip.text = EpisodeGroups.label(range)
            chip.setOnClickListener { selectGroup(range, data.list) }
            groupsBox.addView(chip)
        }
        selectGroup(initial, data.list)
    }

    private fun selectGroup(range: IntRange, all: List<DirectClient.SeriesEpisode>) {
        activeGroup = range
        for (i in 0 until groupsBox.childCount) {
            val chip = groupsBox.getChildAt(i) as TextView
            val label = chip.text.toString()
            val selected = label == EpisodeGroups.label(range)
            // long: 只切换选中状态，沿用与排行榜一致的轻底色，避免重设背景后把紧凑留白覆盖。
            chip.isSelected = selected
            chip.setTextColor(ContextCompat.getColor(this, if (selected) R.color.choice_selected_foreground else R.color.choice_foreground))
        }
        episodeAdapter.submit(all.filter { it.index in range })
    }

    private fun toggleIntro() {
        if (!introCollapsible) return
        introExpanded = !introExpanded
        if (introExpanded) {
            intro.maxLines = Int.MAX_VALUE
            intro.ellipsize = null
        } else {
            intro.maxLines = 8
            intro.ellipsize = android.text.TextUtils.TruncateAt.END
        }
        introToggle.text = if (introExpanded) "收起" else "展开"
    }

    /** long: 非系列剧不显示系列页；加载完成前按标题季号预判，加载后以“是否还有其它季”为准。 */
    private fun updateRelatedTab() {
        val hinted = SeriesAggregator.seasonNumber(detail?.title.orEmpty()) > 1 || (detail?.seasonIndex ?: 0) > 1
        // long: 请求失败代表关系未知，保留可见入口供重试，不能当作已确认的单季剧。
        val isSeries = if (relatedLoaded) SeriesAggregator.hasOtherSeason(relatedSeasons, detail?.id.orEmpty()) else hinted || relatedFailed
        tabRelated.visibility = if (isSeries) View.VISIBLE else View.GONE
        if (!isSeries) {
            if (showingRelated) showRelated(false)
            tabRelatedIndicator.visibility = View.GONE
        }
    }

    /** long: 完整系列列表与选集切换共用已自动加载的结果。 */
    private fun showRelated(show: Boolean) {
        showingRelated = show
        if (show) {
            SectionTabs.apply(tabRelated, tabRelatedIndicator, tabEpisodes, tabEpisodesIndicator)
        } else {
            SectionTabs.apply(tabEpisodes, tabEpisodesIndicator, tabRelated, tabRelatedIndicator)
        }
        if (tabRelated.isGone) tabRelatedIndicator.visibility = View.GONE
        groupScroll.visibility = if (!show && EpisodeGroups.forIndices(detail?.list.orEmpty().map { it.index }).size > 1) View.VISIBLE else View.GONE
        episodeView.visibility = if (show) View.GONE else View.VISIBLE
        relatedList.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) {
            relatedStatus.visibility = View.GONE
            return
        }
        if (relatedLoaded) {
            relatedList.visibility = if (relatedAdapter.itemCount > 0) View.VISIBLE else View.GONE
            relatedStatus.visibility = if (relatedAdapter.itemCount == 0) View.VISIBLE else View.GONE
            return
        }
        if (relatedLoading) {
            relatedStatus.visibility = View.VISIBLE
            relatedList.visibility = View.GONE
            return
        }
        loadRelated()
    }

    private fun loadRelated() {
        if (relatedLoading) return
        relatedLoading = true
        val generation = ++relatedGeneration
        relatedCancellation.cancel()
        val cancellation = TaskCancellation().also { relatedCancellation = it }
        relatedStatus.text = "加载中…"
        relatedStatus.isClickable = false
        relatedStatus.visibility = if (showingRelated) View.VISIBLE else View.GONE
        relatedList.visibility = View.GONE
        relatedThread = Thread {
            val result = runCatching { cancellation.check(); loadSeasons(cancellation) }
            runOnUiThread {
                if (isFinishing || isDestroyed || cancellation.isCancelled) return@runOnUiThread
                if (generation != relatedGeneration) return@runOnUiThread
                relatedLoading = false
                // long: 接口失败不能缓存成“没有相关剧集”，保留重试入口及真实空结果的区别。
                relatedLoaded = result.isSuccess
                relatedFailed = result.isFailure
                val seasons = result.getOrDefault(emptyList())
                relatedStatus.isClickable = result.isFailure
                relatedStatus.isFocusable = result.isFailure
                relatedSeasons = seasons
                relatedAdapter.submit(seasons)
                if (result.isSuccess) enrichDates(seasons)
                // long: 回复只更新数据，是否显示仍服从用户当前选择的 Tab。
                relatedStatus.visibility = if (showingRelated && seasons.isEmpty()) View.VISIBLE else View.GONE
                if (seasons.isEmpty()) relatedStatus.text = if (result.isFailure) "加载失败，点击重试" else "未找到相关剧集"
                relatedList.visibility = if (showingRelated && seasons.isNotEmpty()) View.VISIBLE else View.GONE
                updateRelatedTab()
            }
        }.also { it.start() }
    }

    /** long: 只补缺失日期的季；结果逐条回填，失败保持不显示。 */
    private fun enrichDates(seasons: List<com.duanju.player.core.SeriesAggregator.Season>) {
        datesCancellation.cancel()
        datesThread?.interrupt()
        val missing = seasons.filter { it.onlineDate == null }.map { it.id }
        if (missing.isEmpty()) return
        val cancellation = TaskCancellation().also { datesCancellation = it }
        datesThread = Thread {
            runCatching { loadSeasonDates(missing, cancellation) { id, date -> applySeasonDate(id, date) } }
        }.also { it.start() }
    }

    private fun applySeasonDate(id: String, date: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed || datesCancellation.isCancelled) return@runOnUiThread
            val index = relatedSeasons.indexOfFirst { it.id == id }
            if (index < 0 || relatedSeasons[index].onlineDate != null) return@runOnUiThread
            relatedSeasons = relatedSeasons.toMutableList().also { it[index] = it[index].copy(onlineDate = date) }
            relatedAdapter.submit(relatedSeasons, seriesId)
        }
    }

    /** 打开某一季的详情；当前这一季直接忽略。 */
    private fun openSeason(season: com.duanju.player.core.SeriesAggregator.Season) {
        if (season.id == seriesId) return
        if (!season.playable) {
            android.widget.Toast.makeText(this, "该季还未上线", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(
            Intent(this, DetailActivity::class.java)
                .putExtra("dramaId", season.id)
                .putExtra("title", season.title)
                .putExtra("episodes", season.episodes)
        )
    }

    @OptIn(UnstableApi::class)
    private fun play(episode: Int) {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("dramaId", seriesId)
                .putExtra("title", detail?.title ?: seriesTitle)
                .putExtra("episodes", maxOf(detail?.episodes ?: 0, detail?.list?.maxOfOrNull { it.index } ?: episode))
                .putExtra("startEpisode", episode)
                .putExtra("cover", detail?.cover.orEmpty())
        )
    }

    private fun resumeHistoryEpisode(): Int? {
        if (!intent.getBooleanExtra("fromHistory", false)) return null
        val entry = HistoryStore.find(this, seriesId) ?: return null
        return entry.episode.takeIf { episode -> detail?.list?.any { it.index == episode && !it.disabled } == true }
    }

    private fun renderPlayAction() {
        val data = detail ?: return
        val first = data.list.firstOrNull { !it.disabled }
        val resume = resumeHistoryEpisode()
        playButton.isEnabled = first != null
        playButton.text = when {
            resume != null -> "继续第 $resume 集"
            first != null -> "播放第 ${first.index} 集"
            else -> "暂无可播放剧集"
        }
    }

    override fun onResume() {
        super.onResume()
        renderPlayAction()
        val data = detail ?: return
        executor.execute {
            val exists = runCatching { com.duanju.player.cache.CacheStore.get(applicationContext).series()
                .any { it.id==data.id && (it.catalog!="ready" || it.episodes.any { ep->ep.manual }) } }.getOrDefault(false)
            main.post { if(!isDestroyed && !isFinishing) { persistedCacheTask=exists; renderCacheState() } }
        }
    }

    private fun cacheAllEpisodes() {
        val data = detail ?: return
        if (data.list.none { !it.disabled }) return
        if (persistedCacheTask || EpisodeCacheService.state(data.id)?.phase == com.duanju.player.playback.CacheProgress.Phase.RUNNING) {
            CacheActivity.open(this, data.id)
            return
        }
        runCatching { startCache(data.id, data.title) }.onSuccess {
            persistedCacheTask = true
            cacheAllButton.text = "查看缓存"
            CacheBackgroundAccess.afterStart(this)
            CacheActivity.open(this, data.id)
        }.onFailure {
            AppDialog.Builder(this).setTitle("暂时无法开始缓存")
                .setMessage("请回到详情页后重试。${it.message.orEmpty().take(120)}")
                .setPositiveButton("确定", null).show()
        }
    }

    private fun renderCacheState() {
        val data = detail ?: return
        cacheAllButton.isEnabled = data.list.any { !it.disabled }
        cacheAllButton.text = if(persistedCacheTask) "查看缓存" else EpisodeCacheService.state(data.id)?.takeIf { it.phase==com.duanju.player.playback.CacheProgress.Phase.RUNNING }?.label ?: "缓存全集"
    }

    override fun onStart() {
        super.onStart()
        cacheObserver = EpisodeCacheService.observe { state ->
            if (state.id == seriesId) renderCacheState()
        }
        renderCacheState()
    }

    override fun onStop() {
        cacheObserver?.close()
        cacheObserver = null
        super.onStop()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        executor.shutdownNow()
        detailCancellation.cancel()
        relatedCancellation.cancel()
        relatedThread?.interrupt()
        datesCancellation.cancel()
        datesThread?.interrupt()
    }
}
