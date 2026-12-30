package com.duanju.player

import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.ImageButton
import androidx.appcompat.widget.AppCompatButton
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.isGone
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient
import com.duanju.player.core.VideoCache
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.SeriesAggregator
import com.duanju.player.core.CacheDownload
import com.duanju.player.core.nativeapi.NativeRemoteVideo
import com.duanju.player.core.nativeapi.NativeVideoDataSource
import com.duanju.player.core.nativeapi.NewApiClient
import com.duanju.player.playback.CachedVideoSize
import com.duanju.player.playback.LibrempegMedia
import com.duanju.player.playback.LibrempegSession
import com.duanju.player.playback.MediaTrustRoots
import com.duanju.player.playback.CurrentEpisodeCache
import com.duanju.player.playback.MediaBackgroundGate
import com.duanju.player.playback.SeriesCatalog
import com.duanju.player.playback.CachedPlaybackRecovery
import com.duanju.player.playback.PlaybackWatchdog
import java.io.File
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.CancellationException

@UnstableApi
class PlayerActivity : AppCompatActivity() {

    private lateinit var player: ExoPlayer
    private lateinit var diagnostics: PlaybackDiagnostics
    private lateinit var playerView: PlayerView
    private lateinit var videoContainer: View
    private lateinit var statusView: TextView
    private lateinit var loading: ProgressBar
    private lateinit var playbackError: View
    private var failureMessage: String? = null
    private lateinit var episodeAdapter: EpisodeAdapter
    private lateinit var groupsBox: android.widget.LinearLayout
    private lateinit var groupScroll: View
    private var activeGroup: IntRange? = null
    private lateinit var speedButton: AppCompatButton
    private lateinit var muteButton: ImageButton
    private lateinit var fullscreenButton: ImageButton
    private lateinit var header: View
    private lateinit var episodePanel: View
    private lateinit var root: View
    private lateinit var fullscreenTopBar: View
    private lateinit var fullscreenTitle: TextView
    private lateinit var topBar: TopBar
    private lateinit var tabEpisodes: TextView
    private lateinit var tabEpisodesIndicator: View
    private lateinit var tabRelated: TextView
    private lateinit var tabRelatedIndicator: View
    private lateinit var relatedList: RecyclerView
    private lateinit var relatedStatus: TextView
    private lateinit var relatedAdapter: RelatedAdapter
    private lateinit var episodeList: RecyclerView
    private var relatedSeasons = emptyList<SeriesAggregator.Season>()
    private var relatedLoaded = false
    private var relatedLoading = false
    private var relatedFailed = false
    private var showingRelated = false
    private var relatedThread: Thread? = null
    private var datesThread: Thread? = null
    private var datesCancellation = TaskCancellation()
    private var currentDetail: DirectClient.SeriesDetail? = null
    private var pendingSeasonAdvance: Long? = null
    private var completedGeneration: Long? = null
    private var continuationNote: String? = null
    private var seasonAdvanceCancellation: TaskCancellation? = null
    private var seasonAdvanceFuture: Future<*>? = null
    private var seasonAdvanceAutomatic = false
    private val seasonExecutor = Executors.newSingleThreadExecutor()

    private var dramaId = ""
    private var title = ""
    private var cover = ""
    private var episodes = 1
    private var autoNext = true
    private val playback = PlaybackState()
    private val selectedEpisode get() = playback.selectedEpisode
    private var pendingSeekMs = 0L
    private var currentSpeed = 1f
    private var muted = false
    private var fullscreen = false
    private var television = false
    private var televisionPanel = false
    private var televisionControls = false
    /** 播放代次：每次切集递增，旧集的异步回调据此丢弃。 */
    private val playGeneration get() = playback.generation
    private var playCancellation: TaskCancellation? = null
    private var playFuture: Future<*>? = null
    private var cacheProtection: Closeable? = null
    private var activeRemoteClose: Closeable? = null
    private var currentCache: CurrentEpisodeCache? = null
    internal var mediaBackgroundGate = MediaBackgroundGate.shared
    private var mediaLease: MediaBackgroundGate.Lease? = null
    private var backgroundMediaAllowed = false
    private var waitingForPrefetch = false
    @Volatile private var currentChapters: List<DirectClient.SeriesEpisode>? = null
    private lateinit var catalog: SeriesCatalog
    internal var loadSeries: (String, TaskCancellation) -> DirectClient.SeriesDetail = { id, task ->
        NewApiClient.detail(id, task)
    }
    internal var loadSeasons: (String, DirectClient.SeriesDetail, TaskCancellation) -> List<SeriesAggregator.Season> = { id, detail, task ->
        NewApiClient.seasons(id, detail, task)
    }
    // long: 上线时间按季从网页详情读取；测试注入空实现即可避免真实网络。
    internal var loadSeasonDates: (List<String>, TaskCancellation, (String, String) -> Unit) -> Unit =
        { ids, task, onDate -> NewApiClient.seasonOnlineDates(ids, task, onDate) }
    private val cacheRecoveryAttempts = HashSet<Int>()
    private val decoderRecoveryAttempts = HashSet<Int>()
    // long: 在线阻塞或端点异常时先换备用线路，再考虑整集重建；本集内尝试次数有上限。
    private val stallWatchdog = PlaybackWatchdog()
    private val refreshRecoveries = HashSet<Int>()
    private var activePlan: NewApiClient.Playback? = null
    private var activeUrl: String? = null
    private val usedMediaUrls = HashSet<String>()
    private var lastRequestedEpisode = -1
    @Volatile private var pendingMediaRetry: MediaRetry? = null
    private data class MediaRetry(val plan: NewApiClient.Playback, val url: String)
    private var playingIdentity: VideoCache.Identity? = null
    private var relatedCancellation = TaskCancellation()
    private var pictureInPicture: com.duanju.player.playback.PlaybackPip? = null
    private var pipUi = false
    private var resumed = false
    private var foreground = false
    private var resumeWhenForeground = true
    /** 进度落库节流计数。 */
    private var saveTick = 0

    // 当前视频原始尺寸。全屏时按展示尺寸决定横竖屏，普通页面和小窗仍固定竖屏。
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoRotation = 0
    private var videoPixelRatio = 1f

    // 当前生效的画面宽高比（高/宽）。切集时先用该剧上次记录的比例占位，
    // 避免容器先按上一集的横屏比例布局、拿到真实尺寸后又跳一下（闪一下）。
    private var aspectRatio = 2f   // 未知时按竖屏短剧处理：高度取半屏（与重构前行为一致）
    private var aspectLayoutListener: View.OnLayoutChangeListener? = null
    private var initialPadding: IntArray? = null

    private val speeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 3f, 4f)

    private val executor = Executors.newSingleThreadExecutor()
    internal var prepareEpisode: ((Int, Long, Long, TaskCancellation) -> Unit)? = null
    private val prefetchExecutor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var prefetchTarget = -1
    private var prefetchCancellation: TaskCancellation? = null
    private var prefetchFuture: Future<*>? = null
    private var prefetchRetryRunnable: Runnable? = null
    /** 当前播放器正在读取的缓存文件，用户主动清理时需跳过。 */
    @Volatile private var playingFile: File? = null

    // 状态行展示用的播放信息（集数进度之后的附加文案）。
    @Volatile private var mediaQuality = 0
    @Volatile private var playingBytes = 0L
    @Volatile private var prefetchTmp: File? = null
    @Volatile private var prefetchTotalBytes = 0L
    @Volatile private var prefetchDoneBytes = 0L
    @Volatile private var prefetchPercent = -1
    @Volatile private var prefetchReadyEpisode = -1
    @Volatile private var prefetchReadyBytes = 0L
    @Volatile private var prefetchQuality = 0
    @Volatile private var prefetchElapsedMs = 0L
    @Volatile private var prefetchFailedEpisode = -1

    // 当前集所处的阶段：状态行第一行要能说清楚"正在解析/正在解密下载/已经能播了"。
    @Volatile private var stageReady = false          // true = 已经起播，第一行显示播放进度
    @Volatile private var stageNote = ""              // 阶段文案（解析中/本地缓存/解密下载中…）
    @Volatile private var stagePercent = -1           // 本集下载百分比，-1 表示未知
    @Volatile private var stageTmp: File? = null      // 本集下载中的 .tmp，用来算百分比
    @Volatile private var stageTotalBytes = 0L

    @Volatile private var stageDownloadedBytes = 0L
    private var stageTickCount = 0

    /** 本集下载进度轮询（预取有独立的 prefetchTicker，两者互不影响）。 */
    private val stageTicker = object : Runnable {
        override fun run() {
            val tmp = stageTmp
            if (tmp != null && tmp.exists()) {
                stageDownloadedBytes = tmp.length()
                if (stageTotalBytes > 0L) {
                    stagePercent = (stageDownloadedBytes * 100 / stageTotalBytes).toInt().coerceIn(0, 99)
                }
                renderStatus()
                main.postDelayed(this, 400)
            } else if (++stageTickCount < 8) {
                // long: 缓存线程可能尚未创建临时文件，短暂等待后停止轮询，避免空转。
                main.postDelayed(this, 400)
            }
        }
    }

    /** long: 缓存线程持续写入临时文件，按实际落盘量更新进度，避免把请求进度误报为完成。 */
    private val prefetchTicker = object : Runnable {
        override fun run() {
            if (prefetchTarget <= 0) return
            val tmp = prefetchTmp
            if (tmp != null && tmp.exists()) {
                prefetchDoneBytes = tmp.length()
                if (prefetchTotalBytes > 0L) {
                    prefetchPercent = (prefetchDoneBytes * 100 / prefetchTotalBytes).toInt().coerceIn(0, 99)
                }
            }
            renderStatus()
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        television = TvMode.enabled(this, intent)
        if (television) delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        requestedOrientation = TvMode.screenOrientation(television)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        dramaId = intent.getStringExtra("dramaId") ?: ""
        title = intent.getStringExtra("title") ?: "短剧"
        cover = intent.getStringExtra("cover").orEmpty()
        episodes = intent.getIntExtra("episodes", 1).coerceAtLeast(1)
        // 同一部剧的各集分辨率/朝向基本一致：先用上次记住的比例占位，
        // 切集时容器高度就不会先按旧比例布局再跳到新比例（消除闪一下）。
        aspectRatio = rememberedAspectRatio() ?: aspectRatio

        autoNext = AppSettings.autoNext(this)
        val history = HistoryStore.find(this, dramaId)
        val savedEpisode = history?.episode ?: -1
        val savedPosition = history?.positionMs ?: 0L
        val startEpisode = intent.getIntExtra("startEpisode", 0)
        val restoredEpisode = savedInstanceState?.getInt("player_episode", -1) ?: -1
        // long: 历史总集数可能落后于实际观看集号，先保留续播目标，再异步刷新完整目录。
        episodes = maxOf(episodes, savedEpisode, startEpisode, restoredEpisode)
        val initialEpisode = when {
            restoredEpisode in 1..episodes -> restoredEpisode
            startEpisode in 1..episodes -> startEpisode
            savedEpisode in 1..episodes -> savedEpisode
            else -> 1
        }
        playback.select(initialEpisode)
        // long: 系统重建应恢复当前集与观看意图，不能被详情页传入的初始集覆盖。
        pendingSeekMs = when {
            restoredEpisode == selectedEpisode -> savedInstanceState?.getLong("player_position", 0L)?.coerceAtLeast(0L) ?: 0L
            selectedEpisode == savedEpisode -> savedPosition
            else -> 0L
        }
        currentSpeed = AppSettings.speed(this)

        setContentView(if (television) R.layout.activity_tv_player else R.layout.activity_player)

        player = ExoPlayer.Builder(this, com.duanju.player.playback.HongguoRenderersFactory(this)).build()
        diagnostics = PlaybackDiagnostics(player) {
            val surface = if (::playerView.isInitialized) playerView.videoSurfaceView else null
            "foreground=$foreground stageReady=$stageReady loading=${if (::loading.isInitialized) loading.visibility else -1} " +
                "surface=${surface?.javaClass?.simpleName} size=${surface?.width}x${surface?.height} " +
                "attached=${surface?.isAttachedToWindow} shown=${surface?.isShown} " +
                "valid=${(surface as? android.view.SurfaceView)?.holder?.surface?.isValid}"
        }
        player.setPlaybackSpeed(currentSpeed)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                pictureInPicture?.update()
                updateMediaPriority()
                when (playbackState) {
                    Player.STATE_READY -> {
                        if (player.currentMediaItem?.mediaId != "$playGeneration:$selectedEpisode") return
                        if (pendingSeekMs > 0) {
                            player.seekTo(pendingSeekMs)
                            pendingSeekMs = 0
                        }
                        playback.ready(selectedEpisode, playGeneration)
                        if (BuildConfig.DEBUG) android.util.Log.d("PlaybackTrace", "ready episode=$selectedEpisode position=${player.currentPosition}")
                        if (fullscreen) playerView.hideController()
                    }
                    Player.STATE_ENDED -> {
                        if (BuildConfig.DEBUG) android.util.Log.d("PlaybackTrace", "ended episode=$selectedEpisode")
                        val generation = playGeneration
                        val endedEpisode = selectedEpisode
                        val position = player.currentPosition
                        val duration = player.duration
                        main.post {
                            if (generation != playGeneration || endedEpisode != selectedEpisode || !foreground ||
                                playback.playingEpisode != selectedEpisode) return@post
                            // long: 解码/容器异常会让播放器提前 ENDED；离真实片尾超过 2 秒时按失败恢复，不能直接跳下一集。
                            if (duration > 0L && position < duration - 2000L) {
                                recoverEarlyCompletion(endedEpisode, position, duration)
                            } else onEpisodeEnded()
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    android.util.Log.i("PlaybackTrace", "event=seek episode=$selectedEpisode fromMs=${oldPosition.positionMs} toMs=${newPosition.positionMs}")
                    if (mediaLease != null) {
                        backgroundMediaAllowed = false
                        mediaLease?.allow(false)
                    }
                    // long: 拖动后立即更新状态行，不能等下一个进度轮询才显示目标位置。
                    if (::statusView.isInitialized) renderStatus()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val generation = playGeneration
                val mediaId = player.currentMediaItem?.mediaId
                main.post {
                    if (isDestroyed || generation != playGeneration || mediaId != "$generation:$selectedEpisode") return@post
                    handlePlaybackError(error)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // long: 返回前台后由用户明确点播放恢复跨季接续；后台事件不能重新授权自动播放。
                if (foreground && playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                    resumeWhenForeground = true
                }
                // long: 只有片尾自动接续受暂停影响；手动选季是用户明确操作，暂停不应取消。
                pictureInPicture?.update()
                if (!playWhenReady && seasonAdvanceAutomatic) cancelSeasonAdvance("自动接续已暂停")
            }

            // 首帧真正上屏后才收起 loading：切集时容器高度可能瞬间变化，
            // 若此时就把上一集的旧画面露出来，看起来就是"闪一下"。
            override fun onRenderedFirstFrame() {
                val generation = playGeneration
                main.post {
                    // long: 首帧可能先于 READY 到达，按媒体身份验真，不能因历史尚未就绪而漏掉唯一首帧。
                    if (isDestroyed || failureMessage != null || generation != playGeneration || player.currentMediaItem?.mediaId != "$generation:$selectedEpisode") {
                        if (!isDestroyed) diagnostics.firstFrameDisposition(false, generation)
                        return@post
                    }
                    loading.visibility = View.GONE
                    // 真正出画面了，第一行才切到「播放进度」，之前显示的是解析/下载过程。
                    stageReady = true
                    pictureInPicture?.update()
                    stageNote = ""
                    diagnostics.firstFrameDisposition(true, generation)
                    if (BuildConfig.DEBUG) android.util.Log.d("PlaybackTrace", "firstFrame episode=$selectedEpisode position=${player.currentPosition}")
                    renderStatus()
                    currentCache?.start()
                    updateMediaPriority()
                    // long: 当前集先出画面再预取，避免两个媒体请求争抢首次起播带宽。
                    if (foreground) startPrefetch(selectedEpisode, currentChapters)
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoWidth = videoSize.width
                videoHeight = videoSize.height
                videoRotation = videoSize.unappliedRotationDegrees
                videoPixelRatio = videoSize.pixelWidthHeightRatio
                val displaySize = CachedVideoSize.displaySize(
                    videoWidth,
                    videoHeight,
                    videoRotation,
                    videoPixelRatio
                )
                if (displaySize != null) {
                    aspectRatio = displaySize.second.toFloat() / displaySize.first
                    rememberAspectRatio(aspectRatio)
                }
                applyVideoAspect()
                pictureInPicture?.update()
                if (fullscreen && !pipUi) syncPlaybackOrientation()
            }
        })

        playerView = findViewById(R.id.player_view)
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerView.player = player
        // 播放、切集都不主动弹出控制器，只有触摸播放器区域时显示。
        playerView.controllerAutoShow = false
        videoContainer = findViewById(R.id.video_container)
        applyVideoAspect()
        header = findViewById(R.id.header)
        episodePanel = findViewById(R.id.episode_panel)
        root = findViewById(R.id.root)
        initialPadding = intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        fullscreenTopBar = findViewById(R.id.fullscreen_top_bar)
        fullscreenTitle = findViewById(R.id.fullscreen_title)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.systemBars())
            fullscreenTopBar.setPadding(dp(6) + safe.left, dp(10) + safe.top, dp(6) + safe.right, dp(10))
            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_bottom_bar)?.let { controls ->
                controls.setPadding(dp(6) + if (fullscreen) safe.left else 0, 0,
                    dp(6) + if (fullscreen) safe.right else 0, 0)
                (controls.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                    val bottom = if (fullscreen) safe.bottom else 0
                    if (params.bottomMargin != bottom) { params.bottomMargin = bottom; controls.layoutParams = params }
                }
            }
            insets
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // long: 全屏是一层播放状态，系统返回先退出全屏，避免直接丢失当前播放页面。
                if (television) {
                    if (televisionPanel) showTelevisionPanel(false)
                    else if (playerView.isControllerFullyVisible) { televisionControls = false; playerView.hideController() }
                    else finish()
                } else if (fullscreen) toggleFullscreen() else finish()
            }
        })
        topBar = findViewById<TopBar>(R.id.player_top_bar).apply {
            setTitle(title)
            setOnBackClickListener { finish() }
        }
        updateFullscreenEpisode()
        findViewById<View>(R.id.fullscreen_back).setOnClickListener { toggleFullscreen() }
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            if (fullscreen && !pipUi) fullscreenTopBar.visibility = visibility
        })

        statusView = findViewById(R.id.status)
        loading = findViewById(R.id.loading)
        playbackError = findViewById(R.id.playback_error)
        findViewById<View>(R.id.playback_retry).setOnClickListener {
            val position = if (pendingSeekMs > 0) pendingSeekMs else player.currentPosition.coerceAtLeast(0)
            play(selectedEpisode, position)
        }
        speedButton = playerView.findViewById(R.id.custom_speed)
        muteButton = playerView.findViewById(R.id.custom_mute)
        fullscreenButton = playerView.findViewById(R.id.custom_fullscreen)
        speedButton.text = speedLabel(currentSpeed)
        speedButton.contentDescription = "播放倍速 ${speedLabel(currentSpeed)}，点击切换"
        findViewById<Switch>(R.id.auto_next).apply {
            isChecked = autoNext
            setOnCheckedChangeListener { _, checked ->
                autoNext = checked
                AppSettings.setAutoNext(this@PlayerActivity, checked)
                if (!checked) cancelSeasonAdvance("本集播放完毕，已暂停自动连播")
                renderStatus()
            }
        }

        applyControlDispatcher()
        updateEpisodeButtons()
        speedButton.setOnClickListener { cycleSpeed() }
        muteButton.setOnClickListener {
            muted = !muted
            player.volume = if (muted) 0f else 1f
            muteButton.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on)
            muteButton.contentDescription = if (muted) "取消静音" else "静音"
        }
        fullscreenButton.setOnClickListener { toggleFullscreen() }

        tabEpisodes = findViewById(R.id.tab_episodes)
        tabEpisodesIndicator = findViewById(R.id.tab_episodes_indicator)
        tabRelated = findViewById(R.id.tab_related)
        tabRelatedIndicator = findViewById(R.id.tab_related_indicator)
        relatedList = findViewById(R.id.related_list)
        relatedStatus = findViewById(R.id.related_status)
        relatedStatus.setOnClickListener { if (!relatedLoaded && !relatedLoading) loadRelated() }
        relatedAdapter = RelatedAdapter(dramaId.substringAfter(':')) { season -> openSeason(season) }
        relatedList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        relatedList.adapter = relatedAdapter
        tabEpisodes.setOnClickListener { showRelated(false) }
        tabRelated.setOnClickListener { showRelated(true) }
        updateRelatedTab()

        episodeList = findViewById(R.id.episode_list)
        val list = episodeList
        list.layoutManager = GridLayoutManager(this, EpisodeGroups.columns(resources.configuration.screenWidthDp, resources.configuration.fontScale))
        groupsBox = findViewById(R.id.episode_groups)
        groupScroll = findViewById(R.id.group_scroll)
        episodeAdapter = EpisodeAdapter { episode ->
            if (television) showTelevisionPanel(false)
            play(episode, 0L)
        }
        list.adapter = episodeAdapter
        renderGroups(selectedEpisode)
        if (television) configureTelevisionPlayer()
        startPositionTicker()
        root.post { applyVideoAspect() }
        // long: 小窗展开时尺寸回调晚于模式回调，按最终根布局重新计算普通播放区域高度。
        aspectLayoutListener = View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_ ->
            if(!fullscreen && !pipUi) applyVideoAspect()
        }
        root.addOnLayoutChangeListener(aspectLayoutListener)

        catalog = createCatalog(dramaId.substringAfter(':'))
        // long: 离线缓存起播不等待网络；同一请求结果也供在线解析与后续选集使用。
        catalog.refresh()
        play(selectedEpisode, pendingSeekMs)
        savedInstanceState?.takeIf { it.containsKey("player_playing") }?.let {
            resumeWhenForeground = it.getBoolean("player_playing")
            player.playWhenReady = resumeWhenForeground
        }
        loadRelated()
        pictureInPicture = com.duanju.player.playback.PlaybackPip(this,videoContainer,
            eligible = { stageReady && failureMessage==null && player.playbackState!=Player.STATE_ENDED },
            playing = { player.playWhenReady }, aspect = { aspectRatio },
            toggle = { if(player.playWhenReady) player.pause() else player.play() },
            disabled = { pauseHiddenPlayback();finish() })
        videoContainer.addOnLayoutChangeListener { _,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom ->
            if(left!=oldLeft || top!=oldTop || right!=oldRight || bottom!=oldBottom) pictureInPicture?.update()
        }
        pictureInPicture?.update()
    }

    private fun createCatalog(id: String, initial: DirectClient.SeriesDetail? = null) = SeriesCatalog(
        { task -> loadSeries(id, task) },
        { detail -> main.post {
            if (!isFinishing && !isDestroyed && dramaId.substringAfter(':') == id) applyCatalog(detail)
        } }, initial)

    override fun onResume() {
        super.onResume()
        resumed = true
        foreground = true
        if(pipUi && pictureInPicture?.active!=true) renderPip(false)
        pictureInPicture?.update()
        diagnostics.snapshot("resume")
        // long: 首次进入仍允许已发起的首集准备流程启动；后台暂停标记为 false 时，回前台继续保持暂停。
        if (!resumeWhenForeground) player.playWhenReady = false
        updateMediaPriority()
        if (stageReady && playback.playingEpisode == selectedEpisode) startPrefetch(selectedEpisode)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // long: 进程回收时一并保存播放位置和暂停意图，历史记录仍作为冷启动兜底。
        outState.putInt("player_episode", selectedEpisode)
        outState.putLong("player_position", if (pendingSeekMs > 0L) pendingSeekMs else player.currentPosition.coerceAtLeast(0L))
        outState.putBoolean("player_playing", player.playWhenReady && player.playbackState != Player.STATE_ENDED)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pictureInPicture?.leave()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        saveProgress()
        if(pictureInPicture?.keepPlayingOnPause==true) {
            // long: 画中画仍是可见播放，保留媒体会话、进度与自动连播，不套用普通退后台暂停。
            foreground = true
            updateMediaPriority()
        } else pauseHiddenPlayback()
        diagnostics.snapshot("pause")
    }

    override fun onStop() {
        super.onStop()
        // long: 关闭小窗、锁屏或系统拒绝进入画中画后 Activity 才真正不可见，不能留下后台声音。
        pictureInPicture?.stopped()
        saveProgress()
        pauseHiddenPlayback()
    }

    private fun pauseHiddenPlayback() {
        foreground = false
        cancelSeasonAdvance("自动接续已暂停")
        resumeWhenForeground = false
        player.pause()
        updateMediaPriority()
        pictureInPicture?.update()
    }

    override fun onPictureInPictureModeChanged(inPip:Boolean,newConfig:android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip,newConfig)
        pictureInPicture?.modeChanged()
        foreground = inPip || resumed
        renderPip(inPip)
        updateMediaPriority()
    }

    /** long: 只改变布局，不重建 ExoPlayer；系统全屏恢复时继续当前集、位置、倍速和暂停意图。 */
    private fun renderPip(inPip:Boolean) {
        pipUi = inPip
        // 手机普通页面和系统小窗保持竖屏。全屏播放恢复横屏传感器模式，
        // 这样进入小窗时不会跟着设备旋转，点系统全屏按钮返回后仍能自动横屏。
        syncPlaybackOrientation()
        if(!::playerView.isInitialized) return
        playerView.useController = !inPip
        if(inPip) playerView.hideController()
        topBar.visibility = if(inPip || fullscreen) View.GONE else View.VISIBLE
        header.visibility = if(inPip || fullscreen) View.GONE else View.VISIBLE
        episodePanel.visibility = if(inPip || (if(television) !televisionPanel else fullscreen)) View.GONE else View.VISIBLE
        fullscreenTopBar.visibility = if(!inPip && fullscreen && playerView.isControllerFullyVisible) View.VISIBLE else View.GONE
        playbackError.visibility = if(!inPip && failureMessage!=null) View.VISIBLE else View.GONE
        loading.visibility = if(!inPip && !stageReady && failureMessage==null) View.VISIBLE else View.GONE
        val padding = initialPadding ?: intArrayOf(0,0,0,0)
        if(inPip || fullscreen) root.setPadding(0,0,0,0) else root.setPadding(padding[0],padding[1],padding[2],padding[3])
        WindowCompat.setDecorFitsSystemWindows(window,!inPip && !fullscreen)
        if (!inPip) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) controller.hide(WindowInsetsCompat.Type.systemBars())
            else controller.show(WindowInsetsCompat.Type.systemBars())
        }
        applyVideoAspect()
        ViewCompat.requestApplyInsets(root)
    }

    override fun onDestroy() {
        super.onDestroy()
        pictureInPicture?.close()
        pictureInPicture = null
        main.removeCallbacks(ticker)
        main.removeCallbacks(prefetchTicker)
        main.removeCallbacks(stageTicker)
        saveProgress()
        playback.select(selectedEpisode)
        playCancellation?.cancel()
        playFuture?.cancel(true)
        activeRemoteClose?.close()
        activeRemoteClose = null
        currentCache = null
        cancelPrefetch()
        mediaLease?.close()
        mediaLease = null
        if (::catalog.isInitialized) catalog.close()
        cancelSeasonAdvance()
        seasonExecutor.shutdownNow()
        executor.shutdownNow()
        prefetchExecutor.shutdownNow()
        diagnostics.close()
        player.release()
        relatedCancellation.cancel()
        relatedThread?.interrupt()
        datesCancellation.cancel()
        datesThread?.interrupt()
        cacheProtection?.close()
        main.removeCallbacksAndMessages(null)
    }

    internal fun applyCatalog(detail: DirectClient.SeriesDetail) {
        if (detail.id != dramaId.substringAfter(':')) return
        currentDetail = detail
        currentChapters = detail.list
        val updated = maxOf(1, selectedEpisode, detail.episodes, detail.list.maxOfOrNull { it.index } ?: 0)
        if (episodes != updated) {
            episodes = updated
            renderGroups(selectedEpisode)
            groupScroll.visibility = if (!showingRelated && episodes > EpisodeGroups.SIZE) View.VISIBLE else View.GONE
            updateEpisodeButtons()
            renderStatus()
            saveProgress()
        }
        updateRelatedTab()
        if (stageReady && foreground) startPrefetch(selectedEpisode, currentChapters)
    }

    internal fun handlePlaybackError(error: PlaybackException) {
        // long: 真机硬解运行中可能短暂失败；同一集每次进入播放页只自动重建一次，保留缓存与暂停意图。
        if (foreground && !isFinishing && !isDestroyed && error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED &&
            decoderRecoveryAttempts.add(selectedEpisode)) {
            val position = if (pendingSeekMs > 0) pendingSeekMs else player.currentPosition.coerceAtLeast(0)
            val resume = player.playWhenReady && resumeWhenForeground
            android.util.Log.w("PlaybackRecovery", "event=decoder_retry episode=$selectedEpisode code=${error.errorCode} positionMs=$position")
            play(selectedEpisode, position)
            resumeWhenForeground = resume
            player.playWhenReady = resume
            return
        }
        val cached = playingFile
        val identity = playingIdentity
        if (cached != null && identity != null && CachedPlaybackRecovery.shouldInvalidate(error) &&
            cacheRecoveryAttempts.add(selectedEpisode)) {
            val position = if (pendingSeekMs > 0) pendingSeekMs else player.currentPosition.coerceAtLeast(0)
            player.stop()
            val removed = runCatching { VideoCache.invalidate(cached, identity) }.getOrDefault(false)
            if (removed) {
                com.duanju.player.core.CacheMeta.remove(this, cached)
                android.util.Log.w("PlaybackCache", "event=invalidated episode=$selectedEpisode code=${error.errorCode}")
                play(selectedEpisode, position)
                return
            }
        }
        // long: 解码失败换线路无意义，只有网络/容器类错误才尝试备用地址和重新取流。
        if (error.errorCode != PlaybackException.ERROR_CODE_DECODING_FAILED) {
            if (tryAlternative("player_error code=${error.errorCode}")) return
            if (refreshMediaPlan("player_error code=${error.errorCode}")) return
        }
        showPlaybackError("播放错误：${error.message}")
    }

    /** long: 在线线路异常时先切同一清晰度的备用地址，直到备用地址用完；本地缓存不参与线路轮换。 */
    private fun tryAlternative(reason: String): Boolean {
        if (playingFile != null || !foreground || isFinishing || isDestroyed || failureMessage != null) return false
        val plan = activePlan ?: return false
        val current = activeUrl
        val next = plan.alternatives.firstOrNull { it != current && it !in usedMediaUrls } ?: return false
        usedMediaUrls += next
        val position = if (pendingSeekMs > 0) pendingSeekMs else player.currentPosition.coerceAtLeast(0)
        android.util.Log.w("PlaybackRecovery", "event=alternative episode=$selectedEpisode reason=$reason try=${usedMediaUrls.size}")
        pendingMediaRetry = MediaRetry(plan, next)
        val resume = player.playWhenReady && resumeWhenForeground
        play(selectedEpisode, position)
        resumeWhenForeground = resume
        player.playWhenReady = resume
        return true
    }

    /** long: 提前结束按失败处理；先换线路，再重新取流一次，避免把异常片尾当作正常连播。 */
    private fun recoverEarlyCompletion(episode: Int, positionMs: Long, durationMs: Long) {
        android.util.Log.w("PlaybackRecovery",
            "event=early_completion episode=$episode positionMs=$positionMs durationMs=$durationMs")
        val cached = playingFile
        val identity = playingIdentity
        // long: 提前片尾说明缓存虽非空却不完整，按 inode 身份隔离后重取，避免旧播放器误删新文件。
        if (cached != null && identity != null && cacheRecoveryAttempts.add(episode)) {
            val resume = player.playWhenReady && resumeWhenForeground
            player.stop()
            val removed = runCatching { VideoCache.invalidate(cached, identity) }.getOrDefault(false)
            if (removed) {
                com.duanju.player.core.CacheMeta.remove(this, cached)
                android.util.Log.w("PlaybackCache", "event=invalidated_early_end episode=$episode")
                play(episode, positionMs.coerceAtLeast(0L))
                resumeWhenForeground = resume
                player.playWhenReady = resume
                return
            }
        }
        if (tryAlternative("early_completion")) return
        if (refreshMediaPlan("early_completion")) return
        showPlaybackError("视频提前结束，请重试本集")
    }

    /** long: 放弃旧线路与旧签名地址，重新请求播放模型一次；每集最多一次，避免无界重试。 */
    private fun refreshMediaPlan(reason: String): Boolean {
        if (playingFile != null || !foreground || isFinishing || isDestroyed || failureMessage != null) return false
        if (!refreshRecoveries.add(selectedEpisode)) return false
        val position = if (pendingSeekMs > 0) pendingSeekMs else player.currentPosition.coerceAtLeast(0)
        android.util.Log.w("PlaybackRecovery", "event=refresh_plan episode=$selectedEpisode reason=$reason")
        pendingMediaRetry = null
        activePlan = null
        activeUrl = null
        usedMediaUrls.clear()
        val resume = player.playWhenReady && resumeWhenForeground
        play(selectedEpisode, position)
        resumeWhenForeground = resume
        player.playWhenReady = resume
        return true
    }

    /** long: 前台播放 20 秒没有位置进展视为卡住；先换线路，再重建一次，最后落到可重试错误页。 */
    private fun checkPlaybackStall() {
        if (!::player.isInitialized) return
        val active = foreground && stageReady && failureMessage == null && !waitingForPrefetch
        val playing = player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        if (!stallWatchdog.stalled(player.currentPosition, playing, active, SystemClock.elapsedRealtime())) return
        stallWatchdog.reset()
        if (tryAlternative("position_stalled_20s")) return
        if (refreshMediaPlan("position_stalled_20s")) return
        showPlaybackError("播放卡住，自动恢复未成功")
    }

    /** 选集按 30 集分组；切换剧集时自动跳到所在分组。 */
    private fun renderGroups(selected: Int) {
        val ranges = EpisodeGroups.ranges(episodes)
        groupsBox.removeAllViews()
        if (ranges.isEmpty()) {
            groupScroll.visibility = View.GONE
            return
        }
        if (ranges.size <= 1) {
            groupScroll.visibility = View.GONE
            activeGroup = ranges.first()
            episodeAdapter.submit((1..episodes).toList(), selected)
            return
        }
        ranges.forEach { range ->
            val chip = layoutInflater.inflate(R.layout.item_group_chip, groupsBox, false) as TextView
            chip.text = EpisodeGroups.label(range)
            if (television) { chip.textSize = 18f; chip.setPadding(dp(12), dp(8), dp(12), dp(8)) }
            chip.setOnClickListener { selectGroup(range, selectedEpisode) }
            TvMode.styleFocusable(chip)
            groupsBox.addView(chip)
        }
        selectGroup(EpisodeGroups.groupOf(selected, episodes) ?: ranges.first(), selected)
    }

    private fun selectGroup(range: IntRange, selected: Int) {
        activeGroup = range
        for (i in 0 until groupsBox.childCount) {
            val chip = groupsBox.getChildAt(i) as TextView
            val isSelected = chip.text.toString() == EpisodeGroups.label(range)
            // long: 分组选择只更新状态，不重设背景和 padding，两页共用紧凑的30dp可见底色。
            chip.isSelected = isSelected
            chip.setTextColor(
                androidx.core.content.ContextCompat.getColor(this,
                    if (isSelected) R.color.choice_selected_foreground else R.color.choice_foreground)
            )
        }
        episodeAdapter.submit(range.toList(), selected)
    }

    private fun syncGroup(episode: Int) {
        if (episodes <= EpisodeGroups.SIZE) return
        val group = EpisodeGroups.groupOf(episode, episodes) ?: return
        val selectedChip = activeGroup
        if (selectedChip == group) {
            episodeAdapter.setSelected(episode)
            return
        }
        selectGroup(group, episode)
        // 让当前分组 chip 滚入可视区
        val index = groupsBox.indexOfChild(
            (0 until groupsBox.childCount).map { groupsBox.getChildAt(it) }
                .firstOrNull { (it as TextView).text.toString() == EpisodeGroups.label(group) }
        )
        if (index >= 0) groupScroll.post { (groupScroll as android.widget.HorizontalScrollView).smoothScrollTo(groupsBox.getChildAt(index).left, 0) }
    }

    /**
     * 自定义控制器按钮：快退/快进 15 秒，上一集/下一集切换剧集。
     * 不用 exo_prev/exo_next 原生按钮——PlayerView 每次刷新控制器都会重建它们的点击监听，
     * 直接 setOnClickListener 会被覆盖（这就是“下一集点不动”的原因）。
     */
    private fun applyControlDispatcher() {
        playerView.findViewById<View>(R.id.custom_rewind)?.setOnClickListener {
            player.seekTo((player.currentPosition - 15000).coerceAtLeast(0))
        }
        playerView.findViewById<View>(R.id.custom_forward)?.setOnClickListener {
            val duration = if (player.duration > 0) player.duration else Long.MAX_VALUE
            player.seekTo((player.currentPosition + 15000).coerceAtMost(duration))
        }
        playerView.findViewById<View>(R.id.custom_prev)?.setOnClickListener {
            if (selectedEpisode > 1) play(selectedEpisode - 1, 0L)
        }
        playerView.findViewById<View>(R.id.custom_next)?.setOnClickListener {
            if (selectedEpisode < episodes) play(selectedEpisode + 1, 0L)
        }
    }

    /** 首集/末集时置灰上一集/下一集按钮。 */
    private fun updateEpisodeButtons() {
        if (!::playerView.isInitialized) return
        playerView.findViewById<View>(R.id.custom_prev)?.alpha = if (selectedEpisode > 1) 1f else 0.35f
        playerView.findViewById<View>(R.id.custom_next)?.alpha = if (selectedEpisode < episodes) 1f else 0.35f
        playerView.findViewById<View>(R.id.custom_prev)?.isEnabled = selectedEpisode > 1
        playerView.findViewById<View>(R.id.custom_next)?.isEnabled = selectedEpisode < episodes
    }

    private fun cycleSpeed() {
        val next = (speeds.indexOfFirst { it == currentSpeed } + 1) % speeds.size
        currentSpeed = speeds[next]
        player.setPlaybackSpeed(currentSpeed)
        speedButton.text = speedLabel(currentSpeed)
        speedButton.contentDescription = "播放倍速 ${speedLabel(currentSpeed)}，点击切换"
        AppSettings.setSpeed(this, currentSpeed)
    }

    private fun speedLabel(value: Float): String =
        if (value == value.toInt().toFloat()) "${value.toInt()}×" else "${value}×"

    private fun aspectPrefs() =
        getSharedPreferences("duanju_aspect", MODE_PRIVATE)

    /** 按剧（seriesId）记录上次已知的画面比例，返回 高/宽。 */
    private fun rememberedAspectRatio(): Float? {
        val prefs = aspectPrefs()
        val key = "ratio_" + dramaId.substringAfter(':')
        val v = prefs.getFloat(key, 0f)
        return if (v > 0.05f && v < 20f) v else null
    }

    private fun rememberAspectRatio(ratio: Float) {
        if (ratio <= 0.05f || ratio >= 20f) return
        aspectPrefs().edit()
            .putFloat("ratio_" + dramaId.substringAfter(':'), ratio)
            .apply()
    }

    /**
     * 同剧已缓存的分集（含预取好的下一集）可以直接读出真实宽高，
     * 这样切集时不必等本集下载完就能把容器定到正确高度。
     */
    private fun probeCachedAspect(seriesId: String): Float? {
        val dir = File(cacheDir, "direct")
        if (!dir.isDirectory) return null
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("${seriesId}_") && f.name.endsWith(".mp4") }
            ?: return null
        for (f in files.sortedByDescending { it.lastModified() }) {
            val size = com.duanju.player.core.DirectClient.probeSize(f) ?: continue
            if (size.first > 0 && size.second > 0) return size.second.toFloat() / size.first
        }
        return null
    }

    /**
     * 让视频容器贴合画面比例：横屏视频不再在上下留大块黑边，
     * 竖屏视频受屏高上限约束，尽量增大画面宽度。
     */
    private fun applyVideoAspect() {
        if (!::videoContainer.isInitialized) return
        if(pipUi) {
            val params = videoContainer.layoutParams as android.widget.LinearLayout.LayoutParams
            val width = if(television) 0 else ViewGroup.LayoutParams.MATCH_PARENT
            val weight = if(television) 1f else 0f
            if(params.width!=width || params.height!=ViewGroup.LayoutParams.MATCH_PARENT || params.weight!=weight) {
                params.width=width;params.height=ViewGroup.LayoutParams.MATCH_PARENT;params.weight=weight
                videoContainer.layoutParams=params
            }
            return
        }
        if (television && ::episodePanel.isInitialized) {
            val current = videoContainer.layoutParams as? android.widget.LinearLayout.LayoutParams
            if (current?.width != 0 || current.height != ViewGroup.LayoutParams.MATCH_PARENT || current.weight != 1f) {
                videoContainer.layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            return
        }
        val metrics = resources.displayMetrics
        val params = videoContainer.layoutParams
        val paramsHeight = if (fullscreen) {
            ViewGroup.LayoutParams.MATCH_PARENT
        } else {
            val ratio = aspectRatio
            // 竖屏剧：播放器窗口与下方内容各占一半，避免播放器吃掉整屏；
            // 横屏剧：按画面比例收紧，尽量不留黑边（通常比一半矮）。
            // 用容器实际宽度而非屏幕宽计算，否则比画面多出的宽度会造成上下 letterbox（浅色主题下是白边）。
            val containerWidth = videoContainer.width.takeIf { it > 0 }
                ?: playerView.width.takeIf { it > 0 }
                ?: metrics.widthPixels
            val rootHeight = if (::root.isInitialized && root.height > 0) root.height else metrics.heightPixels
            val barHeight = if (::topBar.isInitialized) topBar.height else 0
            val half = ((rootHeight - barHeight) * 0.5f).toInt().coerceAtLeast(1)
            val h = minOf(half, (containerWidth * ratio).toInt())
            h
        }
        // 高度没变时不要重复赋值：setLayoutParams 会触发 requestLayout，
        // 而 OnLayoutChangeListener 又会在布局后回调本方法，无条件赋值会形成死循环。
        if (params.height != paramsHeight) {
            params.height = paramsHeight
            videoContainer.layoutParams = params
        }
        // 竖屏视频在横向容器里 FIT 会左右留黑边（容器背景为黑色，与原生行为一致）；
        // 不能用 ZOOM：竖屏短剧在接近方形的容器里会被裁掉近一半画面高度。
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    }

    private fun toggleFullscreen() {
        if (television) { showTelevisionPanel(!televisionPanel); return }
        fullscreen = !fullscreen
        syncPlaybackOrientation()
        topBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        header.visibility = if (fullscreen) View.GONE else View.VISIBLE
        episodePanel.visibility = if (fullscreen) View.GONE else View.VISIBLE
        if (fullscreen) {
            fullscreenTopBar.visibility = View.VISIBLE
        } else {
            fullscreenTopBar.visibility = View.GONE
        }
        if (fullscreen) {
            root.setPadding(0, 0, 0, 0)
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            // 退出全屏时不能凭空加 padding：root 原本没有 padding（XML 未设置），
            // 加了之后播放器左右各缩进 22px，浅色主题下露出底色即“左右白边”。
            // 恢复进全屏前记录的真实 padding 与 inset 行为。
            val p = initialPadding
            if (p != null) {
                root.setPadding(p[0], p[1], p[2], p[3])
            } else {
                root.setPadding(0, 0, 0, 0)
            }
            WindowCompat.setDecorFitsSystemWindows(window, true)
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
        fullscreenButton.setImageResource(if (fullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen_enter)
        fullscreenButton.contentDescription = if (fullscreen) "退出全屏" else "全屏"
        ViewCompat.requestApplyInsets(root)
        applyVideoAspect()
        if (!fullscreen) {
            // 退出全屏后 insets 恢复需要多轮布局才能稳定；只算一次拿到的 root.height
            // 仍是中间态（复现为播放器高度 1029/399px、画面两侧露底色）。改为每次布局
            // 都重算：高度与上次相同时不再触发 requestLayout，视图树稳定后自然收敛。
            // 注意：ViewTreeObserver 在布局合并时会换实例导致监听失效，
            // 必须挂在 View 自身的 OnLayoutChangeListener 上。
            if (aspectLayoutListener == null) {
                aspectLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    if (!fullscreen && ::videoContainer.isInitialized) applyVideoAspect()
                }
                root.addOnLayoutChangeListener(aspectLayoutListener)
            }
        }
    }

    /** 手机普通播放页和画中画固定竖屏，全屏按视频展示尺寸决定横竖屏。 */
    private fun syncPlaybackOrientation() {
        if (television) return
        val orientation = if (fullscreen && !pipUi && isLandscapeVideo()) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
    }

    /**
     * 根据播放器报告的展示尺寸判断方向。旋转元数据和非方形像素需要先纳入展示尺寸，
     * 否则竖屏视频可能被误判成横屏，或者横屏视频在全屏时仍停留在竖屏。
     */
    private fun isLandscapeVideo(): Boolean {
        val displaySize = CachedVideoSize.displaySize(videoWidth, videoHeight, videoRotation, videoPixelRatio)
            ?: player.videoSize.let { size ->
                CachedVideoSize.displaySize(size.width, size.height, size.unappliedRotationDegrees, size.pixelWidthHeightRatio)
            }
        if (displaySize != null) return displaySize.first > displaySize.second
        return aspectRatio < 1f
    }

    private fun updateFullscreenEpisode() {
        if (::fullscreenTitle.isInitialized) {
            fullscreenTitle.text = "$title - 第${selectedEpisode}集"
        }
    }

    /** long: 电视复用播放会话，布局独立为全屏视频和可收起侧栏，避免复制媒体状态机。 */
    private fun configureTelevisionPlayer() {
        fullscreen = true
        topBar.visibility = View.GONE
        fullscreenTopBar.visibility = View.GONE
        statusView.textSize = 16f
        episodeList.layoutManager = GridLayoutManager(this, 4)
        listOf(tabEpisodes, tabRelated, relatedStatus, findViewById<View>(R.id.auto_next)).forEach { TvMode.styleFocusable(it) }
        listOf(R.id.custom_prev, R.id.custom_next, R.id.custom_rewind, R.id.custom_forward,
            R.id.custom_speed, R.id.custom_mute, R.id.custom_fullscreen, androidx.media3.ui.R.id.exo_play_pause).forEach { id ->
            playerView.findViewById<View>(id)?.let { TvMode.styleFocusable(it) }
        }
        playerView.controllerShowTimeoutMs = 8000
        fullscreenButton.contentDescription = "选集与系列（菜单键）"
        fullscreenButton.setImageResource(R.drawable.ic_tv_episodes)
        playerView.isFocusable = true
        playerView.requestFocus()
    }

    private fun showTelevisionPanel(show: Boolean) {
        televisionPanel = show
        televisionControls = false
        episodePanel.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            playerView.hideController()
            if (showingRelated && tabRelated.visibility == View.VISIBLE) tabRelated.requestFocus() else tabEpisodes.requestFocus()
        } else {
            playerView.showController()
            playerView.requestFocus()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (television && ::playerView.isInitialized && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) showTelevisionPanel(!televisionPanel)
            return true
        }
        if (television && ::playerView.isInitialized && !televisionPanel && playbackError.visibility != View.VISIBLE) {
            if (!playerView.isControllerFullyVisible) televisionControls = false
            val direct = !televisionControls || event.keyCode in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            if (direct && event.keyCode in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (player.playWhenReady) player.pause() else player.play()
                        KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
                        KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
                        KeyEvent.KEYCODE_DPAD_LEFT -> player.seekTo((player.currentPosition - 15000).coerceAtLeast(0))
                        KeyEvent.KEYCODE_DPAD_RIGHT -> player.seekTo((player.currentPosition + 15000).coerceAtMost(player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
                        KeyEvent.KEYCODE_DPAD_DOWN -> showTelevisionPanel(true)
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            televisionControls = true
                            playerView.showController()
                            playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
                        }
                        KeyEvent.KEYCODE_MEDIA_NEXT -> if (selectedEpisode < episodes) play(selectedEpisode + 1, 0)
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (selectedEpisode > 1) play(selectedEpisode - 1, 0)
                    }
                    if (!televisionPanel) { fullscreenTopBar.visibility = View.VISIBLE; playerView.showController() }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }



    private fun play(episode: Int, startMs: Long) {
        if (episode !in 1..episodes) return
        if (episode != lastRequestedEpisode) {
            // long: 换集才清空备用线路与恢复预算；同集恢复沿用本集已尝试的线路，回到旧集则重新计数。
            lastRequestedEpisode = episode
            pendingMediaRetry = null
            activePlan = null
            activeUrl = null
            usedMediaUrls.clear()
            refreshRecoveries.clear()
        }
        stallWatchdog.reset()
        cancelSeasonAdvance()
        completedGeneration = null
        continuationNote = null
        // long: 真机复现跳集竞态需要准确的事件顺序，Debug 日志只记录集号，不输出取流地址或密钥。
        if (BuildConfig.DEBUG) android.util.Log.d("PlaybackTrace", "选择播放 episode=$episode prefetch=$prefetchTarget")
        // long: 先保存实际媒体，再停止旧集；准备新集期间不能拿旧进度配新集号。
        saveProgress()
        playCancellation?.cancel()
        playFuture?.cancel(true)
        activeRemoteClose?.close()
        activeRemoteClose = null
        currentCache = null
        playingFile = null
        playingIdentity = null
        player.stop()
        player.clearMediaItems()
        cacheProtection?.close()
        cacheProtection = VideoCache.protect(episodeCacheFile(episode))
        val generation = playback.select(episode)
        diagnostics.begin(generation, episode, startMs, AppSettings.prefetchNext(this), autoNext)
        val cancellation = TaskCancellation()
        playCancellation = cancellation
        resumeWhenForeground = true
        playerView.hideController()
        val waiting = if (prefetchTarget == episode) prefetchFuture else null
        waitingForPrefetch = waiting != null
        if (waiting == null) cancelPrefetch()
        // long: 选中正在预取的集会等待成品，此时必须放行该任务，否则首帧门槛形成互等。
        if (BuildConfig.LIBREMPEG_MEDIA) {
            if (mediaLease == null) mediaLease = mediaBackgroundGate.acquire()
            mediaLease?.allow(waiting != null)
        }
        backgroundMediaAllowed = waiting != null
        updateFullscreenEpisode()
        episodeAdapter.setSelected(episode)
        syncGroup(episode)
        updateEpisodeButtons()
        pendingSeekMs = startMs
        failureMessage = null
        playbackError.visibility = View.GONE
        loading.visibility = View.VISIBLE
        mediaQuality = 0
        playingBytes = 0L
        stageReady = false
        pictureInPicture?.update()
        stageNote = if (waiting != null) "等待预取完成…" else "准备播放…"
        stagePercent = -1
        stageTmp = null
        stageDownloadedBytes = 0L
        stageTotalBytes = 0L
        main.removeCallbacks(stageTicker)
        renderStatus()
        // long: 后台线程固定持有起播时的剧和目录，换季后旧任务也不能读取新季身份。
        val seriesId = dramaId.substringAfter(':')
        val requestCatalog = catalog
        val prepare = prepareEpisode
        playFuture = executor.submit {
            try {
                // long: 接管同一集的预取必须等原任务退出，不能超时后再用同一路径启动第二次下载。
                if (waiting != null) {
                    try { waiting.get() } catch (_: CancellationException) { cancellation.check() }
                }
                cancellation.check()
                if (prepare != null) prepare(episode, startMs, generation, cancellation)
                else playDirect(seriesId, requestCatalog, episode, startMs, generation, cancellation)
            } catch (e: Exception) {
                if (!cancellation.isCancelled) {
                    android.util.Log.d("PlayerActivity", "第${episode}集播放失败：${e.message}")
                    postPlayback(episode, generation, cancellation) {
                        diagnostics.preparationError(e)
                        showPlaybackError("失败：${e.message}")
                    }
                }
            }
        }
    }

    private fun showPlaybackError(message: String) {
        // long: 失败态必须停止转圈并持久显示，预取/进度轮询不能把失败原因覆盖成“准备播放”。
        main.removeCallbacks(stageTicker)
        stageTmp = null
        loading.visibility = View.GONE
        failureMessage = message
        // long: 准备失败也必须交还调度权，不能等未发生的首帧或 nativePlayback 标记恢复全局开关。
        cancelPrefetch()
        currentCache?.close()
        currentCache = null
        mediaLease?.close()
        mediaLease = null
        playbackError.visibility = if(pipUi) View.GONE else View.VISIBLE
        if (television) findViewById<View>(R.id.playback_retry).requestFocus()
        renderStatus()
    }

    private fun postPlayback(episode: Int, generation: Long, cancellation: TaskCancellation,
        onDiscard: () -> Unit = {}, block: () -> Unit) {
        main.post {
            if (!isFinishing && !isDestroyed && !cancellation.isCancelled && playback.isCurrent(episode, generation)) block()
            else onDiscard()
        }
    }

    /** long: 当前集在线读取，下集完整缓存；每代播放独占远端会话，切集取消会关闭全部在途请求。 */
    private fun playDirect(seriesId: String, requestCatalog: SeriesCatalog, episode: Int, startMs: Long,
        generation: Long, cancellation: TaskCancellation) {
        val dir = VideoCache.dir(this)
        val outFile = File(dir, "${seriesId}_$episode.mp4")
        val cacheHit = VideoCache.isComplete(outFile)
        val retry = pendingMediaRetry
        if (retry != null) pendingMediaRetry = null
        var chapters: List<DirectClient.SeriesEpisode>? = null
        var quality = com.duanju.player.core.CacheMeta.get(this, outFile)?.first ?: 0
        var media: NewApiClient.Playback? = retry?.plan
        var streamUrl: String? = retry?.url
        var remote: NativeRemoteVideo? = null
        var nativeMedia: LibrempegMedia? = null
        var episodeCache: CurrentEpisodeCache? = null
        var closeSession: Closeable? = null
        try {
            if (!cacheHit) {
                postPlayback(episode, generation, cancellation) {
                    stageNote = if (retry != null) "切换备用线路…" else "解析播放地址…"
                    renderStatus()
                }
                if (media == null) {
                    chapters = requestCatalog.get().list
                    cancellation.check()
                    val videoId = NewApiClient.episodeVideoId(chapters, episode)
                    media = NewApiClient.playback(seriesId, videoId, cancellation = cancellation)
                }
                val plan = media ?: throw java.io.IOException("播放模型缺失")
                streamUrl = retry?.url ?: plan.url
                quality = plan.quality
                val url = streamUrl
                if (BuildConfig.LIBREMPEG_MEDIA) {
                    val trust = MediaTrustRoots.snapshot(this).absolutePath
                    val cache = CurrentEpisodeCache.create(this, outFile, url,
                        if (plan.encrypted) plan.spadeA else null, trust, quality) { file ->
                        postPlayback(episode, generation, cancellation) {
                            playingBytes = file.length()
                            renderStatus()
                        }
                    }
                    episodeCache = cache
                    val session = LibrempegMedia(url, if (plan.encrypted) plan.spadeA else null,
                        trust, cache?.range)
                    nativeMedia = session
                    val registration = cancellation.onCancel { session.close(); cache?.close() }
                    closeSession = Closeable { registration.close(); session.close(); cache?.close() }
                } else {
                    val session = NativeRemoteVideo(url, if (plan.encrypted) plan.spadeA else null)
                    remote = session
                    val registration = cancellation.onCancel { session.close() }
                    closeSession = Closeable { registration.close(); session.close() }
                    session.prepare()
                }
            }
            cancellation.check()
            // long: 索引探测仍有磁盘读取开销，留在准备线程，不能阻塞界面首帧和选集操作。
            val size = if (cacheHit) DirectClient.probeSize(outFile) else null
            val sizeBytes = if (cacheHit) outFile.length() else 0L
            if (cacheHit) {
                VideoCache.touch(outFile)
            }
            cancellation.check()
            val owner = closeSession
            postPlayback(episode, generation, cancellation, onDiscard = { owner?.close() }) {
                activeRemoteClose = owner
                currentCache = episodeCache
                waitingForPrefetch = false
                updateMediaPriority()
                if (chapters != null) currentChapters = chapters
                // long: 记录本集实际使用的线路，异常时只在本集候选之间轮换，不跨集复用。
                activePlan = media
                activeUrl = streamUrl
                streamUrl?.let { usedMediaUrls += it }
                mediaQuality = quality
                playingBytes = sizeBytes
                playingFile = if (cacheHit) outFile else null
                playingIdentity = if (cacheHit) VideoCache.identity(outFile) else null
                if (size != null && size.first > 0 && size.second > 0) {
                    aspectRatio = size.second.toFloat() / size.first
                    rememberAspectRatio(aspectRatio)
                    applyVideoAspect()
                }
                stageNote = if (cacheHit) "本地缓存 · 读取中…" else "连接媒体…"
                renderStatus()
                // long: 真实 CDN 地址只留在会话内部，Media3 的错误和调试输出不应携带签名 URL。
                val item = MediaItem.Builder().setMediaId("$generation:$episode")
                    .setUri(if (cacheHit) android.net.Uri.fromFile(outFile) else android.net.Uri.parse("hongguo://media/current"))
                    .build()
                val session = remote
                val factory = if (session != null) androidx.media3.datasource.DataSource.Factory { NativeVideoDataSource(session) }
                    else androidx.media3.datasource.DefaultDataSource.Factory(this)
                // long: 本地缓存与 Range 必须同样识别 bvc2，否则预取成功后切集仍会只剩音轨。
                val extractors = androidx.media3.extractor.ExtractorsFactory {
                    arrayOf(com.duanju.player.playback.mp4.Mp4Extractor(
                        androidx.media3.extractor.text.SubtitleParser.Factory.UNSUPPORTED))
                }
                val source = nativeMedia?.source(item)
                    ?: androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(factory, extractors).createMediaSource(item)
                diagnostics.sourceReady(cacheHit, quality, if (cacheHit) sizeBytes else session?.total ?: 0L)
                android.util.Log.i("PlaybackTrace", "source=${if (cacheHit) "local" else if (nativeMedia != null) "librempeg" else "range"} episode=$episode bytes=$sizeBytes")
                pendingSeekMs = startMs
                player.setMediaSource(source)
                player.prepare()
                player.playWhenReady = foreground && resumeWhenForeground
                player.setPlaybackSpeed(currentSpeed)
            }
        } catch (e: Exception) {
            closeSession?.close()
            throw e
        }
    }

    /** long: 起播两秒且已缓冲 5 秒余量后才预取，避免零时刻与首帧争抢带宽；不再限制片尾窗口。 */
    private fun prefetchEligible(): Boolean {
        if (!stageReady || !foreground || !::player.isInitialized) return false
        if (player.duration <= 0L) return false
        val position = player.currentPosition
        if (position < 2000L) return false
        return player.bufferedPosition - position >= 5000L
    }

    /** long: 预取任务独立持有取消信号，迟到的结果不能覆盖另一集的预取状态。 */
    private fun startPrefetch(episode: Int, knownChapters: List<DirectClient.SeriesEpisode>? = null, retryRound: Int = 0) {
        val next = episode + 1
        if (!foreground || !AppSettings.prefetchNext(this) || next > episodes || prefetchTarget == next ||
            (prefetchReadyEpisode == next && VideoCache.isComplete(episodeCacheFile(next)))) return
        // long: 首帧就抢带宽会让当前集起播变慢；起播两秒且缓冲有余量后再预取。
        // 冷却后的显式重试不受门槛限制，避免暂停/回前台时把重试静默丢掉。
        if (retryRound == 0 && !prefetchEligible()) return
        cancelPrefetch()
        val cancellation = TaskCancellation()
        prefetchCancellation = cancellation
        val seriesId = dramaId.substringAfter(':')
        val requestCatalog = catalog
        val context = applicationContext
        prefetchTarget = next
        resetPrefetchProgress()
        if (BuildConfig.DEBUG) android.util.Log.d("PlaybackTrace", "开始预取 episode=$next playing=$episode")
        prefetchFuture = prefetchExecutor.submit {
            val startedAt = System.currentTimeMillis()
            val retryable = try {
                cancellation.check()
                prefetchEpisode(seriesId, requestCatalog, next, context, knownChapters, startedAt, cancellation)
                return@submit
            } catch (e: Exception) {
                if (cancellation.isCancelled || Thread.currentThread().isInterrupted) return@submit
                android.util.Log.d("PlayerActivity", "预取第${next}集失败：${e.message}")
                // long: 接口层已消耗本轮重试预算；仅临时网络/服务故障延迟再试，永久错误不能循环下载。
                when (e) {
                    is NewApiClient.ApiException -> e.kind in setOf(NewApiClient.ApiException.Kind.NETWORK, NewApiClient.ApiException.Kind.EMPTY)
                    is java.io.IOException -> true
                    else -> false
                }
            }
            postPrefetch(cancellation) {
                prefetchFailedEpisode = next
                prefetchTarget = -1
                prefetchTmp = null
                main.removeCallbacks(prefetchTicker)
                renderStatus()
                // long: 原因尚未确定的空响应也使用冷却窗口，避免把签名失配误当限流而连续请求。
                if (retryable && retryRound < 3) {
                    val retry = Runnable {
                        prefetchRetryRunnable = null
                        android.util.Log.d(
                            "PlayerActivity",
                            "预取重试触发：foreground=$foreground selected=$selectedEpisode target=$episode"
                        )
                        if (foreground && selectedEpisode == episode) {
                            startPrefetch(episode, knownChapters, retryRound + 1)
                        }
                    }
                    prefetchRetryRunnable = retry
                    main.postDelayed(retry, 20000L)
                    android.util.Log.d("PlayerActivity", "预取第${next}集将在20s后重试(${retryRound + 1}/3)")
                }
            }
        }
    }

    /** 预取一次；成功即返回，异常交给调用方重试。 */
    private fun prefetchEpisode(
        seriesId: String,
        requestCatalog: SeriesCatalog,
        next: Int,
        context: android.content.Context,
        knownChapters: List<DirectClient.SeriesEpisode>?,
        startedAt: Long,
        cancellation: TaskCancellation
    ) {
        val dir = VideoCache.dir(context)
        val outFile = File(dir, "${seriesId}_$next.mp4")
        val cacheHit = VideoCache.isComplete(outFile)
        var quality = com.duanju.player.core.CacheMeta.get(context, outFile)?.first ?: 0
        if (!cacheHit) {
            // long: 缓存首帧可能早于目录刷新，预取共用该请求，避免同一剧同时拉两次详情。
            val chapters = knownChapters ?: requestCatalog.get().list
            cancellation.check()
            val media = NewApiClient.playback(
                seriesId, NewApiClient.episodeVideoId(chapters, next), cancellation = cancellation
            )
            quality = media.quality
            postPrefetch(cancellation) {
                prefetchQuality = media.quality
                prefetchTotalBytes = 0L
            }
            CacheDownload.write(outFile, cancellation, { tmp ->
                postPrefetch(cancellation) {
                    prefetchTmp = tmp
                    main.removeCallbacks(prefetchTicker)
                    main.post(prefetchTicker)
                }
            }, timeoutMs = if (BuildConfig.LIBREMPEG_MEDIA) 0 else java.util.concurrent.TimeUnit.MINUTES.toMillis(10), skipExisting = true) { tmp, task ->
                if (BuildConfig.LIBREMPEG_MEDIA) {
                    LibrempegSession().use { session ->
                        task.onCancel { session.cancel() }.use {
                            session.open(media.url, if (media.encrypted) media.spadeA else null,
                                MediaTrustRoots.snapshot(context).absolutePath, null, true)
                            val total = org.json.JSONObject(session.metadata()).optLong("totalBytes")
                            postPrefetch(cancellation) { prefetchTotalBytes = total }
                            session.remux(tmp.absolutePath)
                            task.check()
                            // long: muxer 关闭完整 MP4 后再刷盘，已有 CacheDownload 的取消锁控制最终发布。
                            java.io.RandomAccessFile(tmp, "rw").use { it.fd.sync() }
                        }
                    }
                } else {
                val remote = NativeRemoteVideo(media.url, if (media.encrypted) media.spadeA else null)
                val registration = task.onCancel { remote.close() }
                try {
                    remote.prepare()
                    val total = remote.total
                    postPrefetch(cancellation) { prefetchTotalBytes = total }
                    java.io.FileOutputStream(tmp).use { output ->
                        var position = 0L
                        while (position < total) {
                            task.check()
                            val length = minOf(512 * 1024L, total - position).toInt()
                            val bytes = remote.read(position, length)
                            if (bytes.isEmpty()) throw java.io.IOException("Range 预取提前结束")
                            output.write(bytes)
                            position += bytes.size
                        }
                        output.fd.sync()
                    }
                } finally {
                    registration.close()
                    remote.close()
                }
                }
            }
            com.duanju.player.core.CacheMeta.put(context, outFile, quality)
        }
        cancellation.check()
        postPrefetch(cancellation) {
            prefetchQuality = quality
            prefetchReadyEpisode = next
            prefetchReadyBytes = outFile.length()
            prefetchElapsedMs = if (cacheHit) 0L else System.currentTimeMillis() - startedAt
            prefetchTarget = -1
            prefetchTmp = null
            main.removeCallbacks(prefetchTicker)
            android.util.Log.d("PlayerActivity", "预取第${next}集完成")
            renderStatus()
        }
    }

    private fun resetPrefetchProgress() {
        prefetchReadyEpisode = -1
        prefetchFailedEpisode = -1
        prefetchPercent = -1
        prefetchDoneBytes = 0L
        prefetchTotalBytes = 0L
        prefetchQuality = 0
        prefetchElapsedMs = 0L
        prefetchTmp = null
        main.removeCallbacks(prefetchTicker)
    }

    private fun postPrefetch(cancellation: TaskCancellation, block: () -> Unit) {
        main.post {
            if (!isDestroyed && !isFinishing && prefetchCancellation === cancellation && !cancellation.isCancelled) block()
        }
    }

    private fun cancelPrefetch() {
        if (BuildConfig.DEBUG && prefetchTarget > 0) android.util.Log.d("PlaybackTrace", "取消预取 episode=$prefetchTarget")
        prefetchRetryRunnable?.let { main.removeCallbacks(it) }
        prefetchRetryRunnable = null
        prefetchCancellation?.cancel()
        prefetchFuture?.cancel(true)
        prefetchCancellation = null
        prefetchFuture = null
        prefetchTarget = -1
        prefetchTmp = null
        prefetchPercent = -1
        prefetchReadyEpisode = -1
        prefetchFailedEpisode = -1
        main.removeCallbacks(prefetchTicker)
    }

    internal fun onEpisodeEnded() {
        if (!foreground || isFinishing || isDestroyed || failureMessage != null ||
            playback.playingEpisode != selectedEpisode || completedGeneration == playGeneration ||
            seasonAdvanceCancellation != null) return
        completedGeneration = playGeneration
        if (!autoNext) {
            continuationNote = "本集播放完毕，已暂停自动连播"
            renderStatus()
            return
        }
        if (selectedEpisode < episodes) play(selectedEpisode + 1, 0L)
        else {
            pendingSeasonAdvance = playGeneration
            continueToNextSeason()
        }
    }

    private fun continueToNextSeason() {
        if (pendingSeasonAdvance != playGeneration || !foreground || !autoNext || !resumeWhenForeground) return
        if (!relatedLoaded) {
            continuationNote = "本季播放完毕，正在加载系列…"
            renderStatus()
            if (!relatedLoading) loadRelated()
            return
        }
        pendingSeasonAdvance = null
        val next = SeriesAggregator.nextSeason(relatedSeasons, dramaId.substringAfter(':'))
        when {
            next == null -> { continuationNote = "已播放至本系列最后一集"; renderStatus() }
            !next.playable -> { continuationNote = "下一季尚未上线：${next.title}"; renderStatus() }
            else -> switchSeason(next, automatic = true)
        }
    }

    private fun cancelSeasonAdvance(message: String? = null) {
        val pending = pendingSeasonAdvance != null || seasonAdvanceCancellation != null
        pendingSeasonAdvance = null
        seasonAdvanceCancellation?.cancel()
        seasonAdvanceFuture?.cancel(true)
        seasonAdvanceCancellation = null
        seasonAdvanceFuture = null
        seasonAdvanceAutomatic = false
        if (pending && message != null) {
            continuationNote = message
            renderStatus()
        }
    }

    /** long: 获取并校验下一季首集后才提交身份切换；后台、手动选集和关闭连播都会撤销在途结果。 */
    private fun switchSeason(season: SeriesAggregator.Season, automatic: Boolean) {
        cancelSeasonAdvance()
        val previousId = dramaId
        val generation = playGeneration
        val cancellation = TaskCancellation()
        seasonAdvanceCancellation = cancellation
        seasonAdvanceAutomatic = automatic
        continuationNote = "正在切换到：${season.title}"
        renderStatus()
        saveProgress()
        seasonAdvanceFuture = seasonExecutor.submit {
            val result = runCatching {
                cancellation.check()
                loadSeries(season.id, cancellation).also { detail ->
                    cancellation.check()
                    check(detail.id == season.id) { "下一季目录与剧集不匹配" }
                    val first = detail.list.singleOrNull { it.index == 1 }
                    check(first != null && !first.disabled && first.vid.isNotBlank()) { "下一季第1集暂不可播放" }
                }
            }
            main.post {
                if (isFinishing || isDestroyed || cancellation.isCancelled || seasonAdvanceCancellation !== cancellation ||
                    previousId != dramaId || generation != playGeneration || !foreground ||
                    (automatic && (!autoNext || !resumeWhenForeground))) return@post
                seasonAdvanceCancellation = null
                seasonAdvanceFuture = null
                seasonAdvanceAutomatic = false
                result.fold(onSuccess = { commitSeason(season, it) }, onFailure = {
                    continuationNote = "切换失败：${it.message ?: "请点击系列重试"}"
                    renderStatus()
                })
            }
        }
    }

    private fun commitSeason(season: SeriesAggregator.Season, detail: DirectClient.SeriesDetail) {
        saveProgress()
        // long: 先使旧媒体进度失效，再更新剧 ID，防止上一季的片尾位置被保存成新季第1集。
        playback.select(1)
        playCancellation?.cancel()
        playFuture?.cancel(true)
        cancelPrefetch()
        activeRemoteClose?.close()
        activeRemoteClose = null
        currentCache = null
        player.stop()
        player.clearMediaItems()
        catalog.close()
        relatedCancellation.cancel()
        relatedThread?.interrupt()
        relatedLoading = false
        relatedLoaded = relatedSeasons.isNotEmpty()
        relatedFailed = false
        dramaId = if (':' in dramaId) "${dramaId.substringBefore(':')}:${season.id}" else season.id
        title = detail.title.ifBlank { season.title }
        cover = detail.cover ?: season.cover.orEmpty()
        episodes = maxOf(1, detail.episodes, detail.list.maxOf { it.index })
        currentDetail = detail
        currentChapters = detail.list
        catalog = createCatalog(season.id, detail)
        cacheRecoveryAttempts.clear()
        decoderRecoveryAttempts.clear()
        resetPrefetchProgress()
        aspectRatio = rememberedAspectRatio() ?: 2f
        videoWidth = 0
        videoHeight = 0
        videoRotation = 0
        videoPixelRatio = 1f
        applyVideoAspect()
        intent.putExtra("dramaId", dramaId).putExtra("title", title).putExtra("cover", cover)
            .putExtra("episodes", episodes).putExtra("startEpisode", 1)
        topBar.setTitle(title)
        relatedAdapter.submit(relatedSeasons, season.id)
        updateRelatedTab()
        renderGroups(1)
        groupScroll.visibility = if (!showingRelated && episodes > EpisodeGroups.SIZE) View.VISIBLE else View.GONE
        play(1, 0L)
    }

    private fun saveProgress() {
        if (!::player.isInitialized) return
        // long: 媒体尚未 READY 时不覆盖历史，尤其不能把续播的原进度改写成下载阶段的 0 秒。
        val progress = playback.progress(player.currentPosition, player.duration) ?: return
        HistoryStore.upsert(this, HistoryEntry(
            id = dramaId, title = title, episodes = episodes,
            episode = progress.episode, positionMs = progress.positionMs,
            updatedAt = System.currentTimeMillis(), cover = cover, durationMs = progress.durationMs
        ))
    }

    private fun status(message: String) {
        statusView.text = message + "\n" + prefetchLine()
    }

    private fun qualitySuffix(): String = if (prefetchQuality > 0) " · ${prefetchQuality}p" else ""

    /** 预取耗时：不足 1 秒显示毫秒，其余保留一位小数秒。 */
    private fun formatElapsed(ms: Long): String = when {
        ms <= 0L -> "-"
        ms < 1000L -> "${ms}ms"
        else -> String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
    }

    /** long: 非系列剧不显示系列页；加载完成前按标题季号预判，加载后以“是否还有其它季”为准。 */
    private fun updateRelatedTab() {
        val hinted = SeriesAggregator.seasonNumber(currentDetail?.title ?: title) > 1 || (currentDetail?.seasonIndex ?: 0) > 1
        // long: 请求失败代表关系未知，保留可见入口供重试，不能当作已确认的单季剧。
        val isSeries = if (relatedLoaded) SeriesAggregator.hasOtherSeason(relatedSeasons, dramaId.substringAfter(':')) else hinted || relatedFailed
        tabRelated.visibility = if (isSeries) View.VISIBLE else View.GONE
        if (!isSeries) {
            if (showingRelated) showRelated(false)
            tabRelatedIndicator.visibility = View.GONE
        }
    }

    /** long: 系列入口复用进入播放页时已自动加载的明确关联关系。 */
    private fun showRelated(show: Boolean) {
        showingRelated = show
        if (show) {
            SectionTabs.apply(tabRelated, tabRelatedIndicator, tabEpisodes, tabEpisodesIndicator)
        } else {
            SectionTabs.apply(tabEpisodes, tabEpisodesIndicator, tabRelated, tabRelatedIndicator)
        }
        if (tabRelated.isGone) tabRelatedIndicator.visibility = View.GONE
        groupScroll.visibility = if (!show && episodes > EpisodeGroups.SIZE) View.VISIBLE else View.GONE
        episodeList.visibility = if (show) View.GONE else View.VISIBLE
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
        relatedCancellation.cancel()
        val cancellation = TaskCancellation().also { relatedCancellation = it }
        val id = dramaId.substringAfter(':')
        val requestCatalog = catalog
        val knownDetail = currentDetail
        relatedStatus.text = "加载中…"
        relatedStatus.isClickable = false
        relatedStatus.visibility = if (showingRelated) View.VISIBLE else View.GONE
        relatedList.visibility = View.GONE
        relatedThread = Thread {
            val result = runCatching {
                cancellation.check()
                val current = knownDetail ?: requestCatalog.get()
                cancellation.check()
                loadSeasons(id, current, cancellation)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed || cancellation.isCancelled || relatedCancellation !== cancellation ||
                    dramaId.substringAfter(':') != id) return@runOnUiThread
                relatedLoading = false
                relatedLoaded = result.isSuccess
                relatedFailed = result.isFailure
                val seasons = result.getOrDefault(emptyList())
                relatedSeasons = seasons
                relatedStatus.isClickable = result.isFailure
                relatedStatus.isFocusable = result.isFailure
                relatedAdapter.submit(seasons)
                if (result.isSuccess) enrichDates(seasons)
                relatedStatus.text = if (result.isFailure) "加载失败，点击重试" else "未找到相关剧集"
                // long: 在途结果可以缓存，但不能抢回用户已离开的相关 Tab。
                relatedStatus.visibility = if (showingRelated && seasons.isEmpty()) View.VISIBLE else View.GONE
                relatedList.visibility = if (showingRelated && seasons.isNotEmpty()) View.VISIBLE else View.GONE
                updateRelatedTab()
                if (pendingSeasonAdvance == playGeneration) {
                    if (result.isSuccess) continueToNextSeason()
                    else {
                        pendingSeasonAdvance = null
                        continuationNote = "系列加载失败，请点击系列重试"
                        renderStatus()
                    }
                } else renderStatus()
            }
        }.also { it.start() }
    }

    /** long: 只补缺失日期的季；逐条回填，切季后旧结果按剧 ID 校验丢弃。 */
    private fun enrichDates(seasons: List<SeriesAggregator.Season>) {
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
        main.post {
            if (isFinishing || isDestroyed || datesCancellation.isCancelled) return@post
            val index = relatedSeasons.indexOfFirst { it.id == id }
            if (index < 0 || relatedSeasons[index].onlineDate != null) return@post
            relatedSeasons = relatedSeasons.toMutableList().also { it[index] = it[index].copy(onlineDate = date) }
            val current = dramaId.substringAfter(':')
            relatedAdapter.submit(relatedSeasons, current)
        }
    }

    /** long: 手动选季和片尾接续共用同一播放页，当前季高亮、缓存和历史随剧 ID 一起切换。 */
    private fun openSeason(season: com.duanju.player.core.SeriesAggregator.Season) {
        if (season.id == dramaId.substringAfter(':')) return
        if (!season.playable) {
            android.widget.Toast.makeText(this, "该季还未上线", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        if (television) showTelevisionPanel(false)
        switchSeason(season, automatic = false)
    }

    /**
     * 状态行两行：第一行本集状态（清晰度/大小/解析下载过程或播放进度），第二行下一集状态。
     * 两行都必须有内容，否则 lineSpacingExtra 不生效会让状态行高度跳动。
     */
    private fun renderStatus() {
        statusView.text = firstLine() + "\n" + prefetchLine()
    }

    /**
     * long: 第一行 = 当前集数 · 清晰度 · 大小 · 缓存状态 · 播放进度，进度固定放在末尾。
     * 未起播时展示阶段（解析中… / 本地缓存读取中… / 解密下载中 42%），
     * 起播后展示播放进度，这样"有没有缓存、卡在哪一步"一眼可见。
     */
    private fun firstLine(): String {
        val episodeLabel = "第${selectedEpisode}/${episodes}集"
        (failureMessage ?: continuationNote)?.let { return "$episodeLabel · $it" }
        val text = StringBuilder(episodeLabel)
        if (mediaQuality > 0) text.append(" · ${mediaQuality}p")
        if (playingBytes > 0L) text.append(" · ${VideoCache.formatSize(playingBytes)}")
        if (stageReady) {
            val position = if (::player.isInitialized) player.currentPosition / 1000 else 0
            val duration = if (::player.isInitialized && player.duration > 0) player.duration / 1000 else 0
            val cache = currentCache
            val progress = cache?.progress()
            when {
                cache?.state == "complete" || playingFile != null -> text.append(" · 已缓存")
                cache?.state == "failed" || progress?.getOrNull(2) == 1L -> text.append(" · 缓存未完成")
                cache?.state == "finalizing" -> text.append(" · 缓存整理中")
                progress != null && progress[1] > 0 -> text.append(" · 缓存${(progress[0] * 100 / progress[1]).coerceAtMost(99)}%")
            }
            text.append(" · ${position}s / ${duration}s")
        } else {
            if (stageNote.isNotEmpty()) text.append(" · ").append(stageNote)
            if (stagePercent >= 0) {
                text.append(" ").append(stagePercent).append('%')
            } else if (stageDownloadedBytes > 0L) {
                // 拿不到源文件总长时用已下载字节表示进度。
                text.append(" ").append(VideoCache.formatSize(stageDownloadedBytes))
            }
        }
        return text.toString()
    }

    /** 某集在播放缓存里的文件（不管存不存在）。 */
    private fun episodeCacheFile(episode: Int): File =
        File(File(cacheDir, "direct"), "${dramaId.substringAfter(':')}_$episode.mp4")

    /** 「1080p · 4.4 MB」这种片段；清晰度未知时只给大小。 */
    private fun cachedSummary(quality: Int, bytes: Long): String {
        val size = VideoCache.formatSize(bytes)
        return if (quality > 0) "${quality}p · $size" else size
    }

    /**
     * 状态行第二行（预取状态）。必须始终返回非空文本：
     * lineSpacingExtra 只在真的有两行时才计入高度，单行文本会让状态行矮一行间距（约 2dp），
     * 表现为切集时下方选集面板轻微跳动。
     */
    private fun prefetchLine(): String {
        if (selectedEpisode >= episodes) {
            val next = SeriesAggregator.nextSeason(relatedSeasons, dramaId.substringAfter(':'))
            return when {
                next != null && !next.playable -> "下一季未上线：${next.title}"
                next != null && autoNext -> "播完接续：${next.title} · 第1集"
                next != null -> "本季最后一集 · 自动连播已关闭"
                relatedLoading -> "本季最后一集 · 正在加载系列…"
                else -> "已是本季最后一集"
            }
        }
        val nextCached = com.duanju.player.core.CacheMeta.get(this, episodeCacheFile(selectedEpisode + 1))
        val prefetchOn = AppSettings.prefetchNext(this)
        // 关了预加载也要报缓存：下一集可能早就下过了，不用等下载就能连播。
        if (!prefetchOn) {
            return if (nextCached != null) {
                "下一集已缓存 · " + cachedSummary(nextCached.first, nextCached.second)
            } else {
                "未开启预加载下一集"
            }
        }
        return when {
            prefetchTarget > 0 && prefetchPercent >= 0 ->
                "下一集预取中" + qualitySuffix() + " · ${prefetchPercent}%"
            prefetchTarget > 0 -> "下一集预取中" + qualitySuffix() + "…"
            prefetchReadyEpisode > 0 -> {
                val quality = if (prefetchQuality > 0) prefetchQuality else (nextCached?.first ?: 0)
                "第${prefetchReadyEpisode}集已预载" + (if (quality > 0) " · ${quality}p" else "") +
                    " · ${VideoCache.formatSize(prefetchReadyBytes)}" +
                    // 命中磁盘缓存时没有下载耗时，别显示"耗时-"
                    if (prefetchElapsedMs > 0L) " · 耗时${formatElapsed(prefetchElapsedMs)}" else " · 已缓存"
            }
            prefetchFailedEpisode > 0 -> "第${prefetchFailedEpisode}集预取失败"
            nextCached != null -> "下一集已缓存 · " + cachedSummary(nextCached.first, nextCached.second)
            else -> "下一集预取待命中…"
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateMediaPriority()
            checkPlaybackStall()
            startGatedPrefetch()
            if (currentCache != null) {
                renderStatus()
            }
            if (::player.isInitialized && player.isPlaying) {
                renderStatus()
                // 状态行每秒刷新，进度每 5 秒落库一次，避免每秒重写历史 JSON
                if (++saveTick % 5 == 0) saveProgress()
            }
            main.postDelayed(this, 1000)
        }
    }

    /** long: 门槛满足后由轮询补启动预取；失败重试仍走原有冷却，不在这里抢跑。 */
    private fun startGatedPrefetch() {
        if (prefetchTarget > 0 || prefetchRetryRunnable != null) return
        val next = selectedEpisode + 1
        if (next > episodes || prefetchReadyEpisode == next || prefetchFailedEpisode == next) return
        if (prefetchEligible()) startPrefetch(selectedEpisode, currentChapters)
    }

    /** long: 首帧前、缓冲或后台时让下载退让；恢复至少五秒缓冲后才继续，避免门槛附近反复抢占。 */
    private fun updateMediaPriority() {
        val lease = mediaLease ?: return
        if (!::player.isInitialized) return
        // long: 预取等待只能在播放页前台让路，退后台必须先撤销媒体租约。
        val allowed = foreground && (waitingForPrefetch || (stageReady && failureMessage == null &&
            (player.playbackState == Player.STATE_ENDED ||
                (player.playbackState == Player.STATE_READY && (!player.playWhenReady ||
                    player.totalBufferedDuration >= if (backgroundMediaAllowed) 2000 else 5000)))))
        backgroundMediaAllowed = allowed
        lease.allow(allowed)
    }

    private fun startPositionTicker() {
        main.postDelayed(ticker, 1000)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
