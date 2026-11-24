package com.duanju.player.core.nativeapi

import android.content.Context
import android.util.Log
import com.duanju.player.core.DirectClient
import com.duanju.player.core.SeriesAggregator
import com.duanju.player.core.TaskCancellation
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** long: guoapp 请求方案；本机注册身份，最终 URL 与精确 body 共同参与完整签名。 */
object NewApiClient {
    private const val HOST_B = "https://api5-normal-sinfonlineb.fqnovel.com"
    private const val HOST_PLAYER = "https://api5-normal-sinfonlinea.fqnovel.com"
    private const val PLAYBACK_PATH = "/novel/player/multi_video_model/player/v1/"
    private const val PLAYBACK_FALLBACK_PATH = "/novel/player/multi_video_model/v1/"
    private const val PLAYBACK_UA = "com.phoenix.read/73932 (Linux; U; Android 12; zh_CN_#Hans; PGT-AN10; Build/V417IR;tt-ok/3.12.13.20)"
    // long: 联想接口独立域名且不签名；带 www 会 301，直接用裸域省一次跳转。
    private const val SUGGEST_URL = "https://hongguoduanju.com/incent_resource/suggestion"
    internal var openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
    internal var diagnosticLogger: (String) -> Unit = { Log.w("NewApiClient", it) }
    @Volatile internal var configuredProfile: NativeApiProfile? = null
    @Volatile internal var registeredDevices: GuoAppDevices? = null
    // long: 空正文也可能是入口不可用，播放先切同签名入口，再按现有上限轮换身份。
    private const val DEVICE_ROTATIONS = 3
    private val NO_MODEL = setOf(ApiException.Kind.EMPTY, ApiException.Kind.STRUCTURE)

    /** long: 启动只加载本机注册的主/辅双设备身份，首次网络请求按需注册，不在主线程做联网操作。 */
    fun configure(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("guoapp-device-v2", Context.MODE_PRIVATE)
        registeredDevices = GuoAppDevices(
            load = { GuoAppDevices.decode(prefs.getString("identity", null)) },
            save = { check(prefs.edit().putString("identity", GuoAppDevices.encode(it)).commit()) { "设备身份保存失败" } },
            register = ::registerDevice
        )
        Log.i("NewApiClient", "profile=guoapp-local-device")
    }

    class Playback(
        val url: String,
        val encrypted: Boolean,
        val spadeA: String?,
        val quality: Int,
        val durationSec: Double,
        val definitions: List<String>,
        val alternatives: List<String> = emptyList()
    )

    class ApiException(message: String, val kind: Kind = Kind.OTHER, cause: Throwable? = null,
        val httpStatus: Int? = null) : IOException(message, cause) {
        enum class Kind { EMPTY, HTTP, BUSINESS, STRUCTURE, MEDIA, NETWORK, OTHER }
    }

    fun home(cancellation: TaskCancellation? = null, offset: Int = 0,
        sessionId: String = "", genre: String? = null): DirectClient.HomePage {
        val selected = genre ?: "short_play"
        require(selected in setOf("short_play", "comic_series", "ai_series") && offset in 0..1_000_000)
        val selectItems = JSONObject()
            .put("category_dim_epoch", JSONArray())
            .put("online_time", JSONArray())
            .put("gender", JSONArray())
            .put("category_dim_role", JSONArray())
            .put("genre", JSONArray().put(selected))
            .put("sort", JSONArray())
            .put("category_dim_theme", JSONArray()).put("creation_status", JSONArray())
        val body = JSONObject()
            .put("filter_ids", "")
            .put("req_scene", if (selected == "short_play") "default" else selected)
            .put("offset", offset)
            .put("need_selector_panel", false)
            .put("limit", 54)
            .put("select_items", selectItems)
            .put("session_id", sessionId)
            .put("req_type", "only_content")
            .put("client_req_type", if (offset == 0) 3 else 2)
        val doc = callAt(GuoAppProfile.HOST, "/reading/distribution/category/landpage/v/", emptyMap(), body, cancellation)
        val data = doc.optJSONObject("data") ?: throw ApiException("首页缺少 data", ApiException.Kind.STRUCTURE)
        val items = cards(JSONObject().put("video_data", data.optJSONArray("video_data") ?: JSONArray()))
        val next = data.optInt("next_offset", offset)
        val session = data.optString("session_id")
        val more = flag(data.opt("has_more")) && next > offset && next <= 1_000_000 && items.isNotEmpty()
        return DirectClient.HomePage(items, next, session, more,
            listOf(DirectClient.HomeFilter("short_play", "真人剧"), DirectClient.HomeFilter("comic_series", "漫剧"),
                DirectClient.HomeFilter("ai_series", "AI剧")))
    }

    fun rankingPage(selection: RankingSelection = RankingSelection(), cursor: RankingCursor? = null,
        cancellation: TaskCancellation? = null): RankingPage {
        require(selection.category.matches(Regex("[A-Za-z0-9_]{1,80}")))
        require(selection.board.isEmpty() || selection.board.matches(Regex("[A-Za-z0-9_]{1,80}")))
        require(selection.panelFilter.isEmpty() || selection.panelFilter.matches(Regex("[A-Za-z0-9_]{1,80}")))
        require(cursor == null || (cursor.selection == selection && cursor.offset in 1..10000))
        val params = linkedMapOf(
            "user_is_login" to "0", "client_template" to "2", "sub_genre" to "0",
            "unlimited_selector_change_type" to "2", "related_book_id" to "0", "screen_width_px" to "1280",
            "inner_algo" to "0", "category_id" to "0", "selected_items" to selection.category, "tab_type" to "26",
            "ecom_category_id" to "0", "idol_tag_id" to "0", "genre" to "0", "limit" to "0",
            "tag_id" to "0", "ecom_refresh_type" to "0", "inner_category_id" to "0", "pad_column_cover" to "0",
            "cell_id" to "7470092475068071998", "sub_tag_id" to "0", "rank_sub_info_id" to "0",
            "cell_sub_id" to "0", "genre_type" to "0", "page" to "0", "client_req_type" to "2",
            "panel_selected_items" to selection.panelFilter,
            "sub_selected_items" to selection.board, "offset" to (cursor?.offset ?: 0).toString()
        )
        cursor?.let {
            params["session_id"] = it.session
            params["rank_version"] = it.version
            params["filter_ids"] = it.filterIds
        }
        val doc = call("/reading/bookapi/bookmall/cell/change/v/", params, null, cancellation)
        val data = doc.optJSONObject("data") ?: throw ApiException("新版榜单缺少 data", ApiException.Kind.STRUCTURE)
        return RankingResponse.parse(data, selection, cursor)
    }

    fun search(keyword: String, cancellation: TaskCancellation? = null): List<DirectClient.HomeDrama> =
        searchPage(keyword, cancellation = cancellation).items.map { it.drama }

    fun searchPage(keyword: String, cursor: SearchCursor? = null, cancellation: TaskCancellation? = null): SearchPage {
        val q = keyword.trim()
        require(q.isNotEmpty() && q.length <= 100)
        require(cursor == null || (cursor.keyword == q && cursor.offset in 1..10000 &&
            cursor.searchId.isNotBlank() && cursor.passback.isNotBlank()))
        val params = linkedMapOf(
            "query" to q, "tab_type" to "29", "offset" to (cursor?.offset ?: 0).toString(), "count" to "10"
        )
        cursor?.let {
            params["search_id"] = it.searchId
            params["passback"] = it.passback
        }
        return SearchResponse.parse(call("/reading/bookapi/search/tab/v/", params, null, cancellation), q, cursor)
    }

    /**
     * long: 搜索联想为公开接口，不需要设备身份与签名；失败只影响联想面板，不影响正式搜索。
     * 上游参考 Xanerix/guoapp 的 provider_hongguo_suggestions.go。
     */
    fun suggestions(query: String, cancellation: TaskCancellation? = null): List<SearchSuggestion> {
        val q = query.trim()
        if (q.isEmpty() || q.length > 100) return emptyList()
        val url = "$SUGGEST_URL?app_id=8662&query=${java.net.URLEncoder.encode(q, "UTF-8")}&count=${SearchSuggestions.LIMIT}"
        var opened: HttpURLConnection? = null
        var registration: java.io.Closeable? = null
        var deadline: java.util.concurrent.ScheduledFuture<*>? = null
        try {
            cancellation?.check()
            val connection = openConnection(URL(url)).also { opened = it }
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", GuoAppProfile.USER_AGENT)
            connection.setRequestProperty("Referer", "https://hongguoduanju.com/")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
            connection.setRequestProperty("Accept-Encoding", "identity")
            registration = cancellation?.onCancel { connection.disconnect() }
            deadline = requestTimer.schedule({ connection.disconnect() }, 8, java.util.concurrent.TimeUnit.SECONDS)
            val status = connection.responseCode
            if (status !in 200..299) throw ApiException("搜索联想 HTTP $status", ApiException.Kind.HTTP, httpStatus = status)
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    cancellation?.check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    // long: 联想响应只需词条，限制体积避免异常响应拖慢输入。
                    if (output.size() + count > 256 * 1024) return emptyList()
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (bytes.isEmpty()) return emptyList()
            return SearchSuggestions.parse(String(bytes, Charsets.UTF_8))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: IOException) {
            cancellation?.check()
            throw ApiException("搜索联想网络失败", ApiException.Kind.NETWORK, e)
        } finally {
            deadline?.cancel(false)
            registration?.close()
            opened?.disconnect()
        }
    }

    fun detail(seriesId: String, cancellation: TaskCancellation? = null): DirectClient.SeriesDetail {
        require(seriesId.matches(Regex("[0-9]{1,32}")))
        val body = JSONObject().put("series_id", seriesId)
        val doc = call("/novel/player/video_detail/v1/", emptyMap(), body, cancellation)
        val video = doc.optJSONObject("data")?.optJSONObject("video_data")
            ?: throw ApiException("新版详情无该剧数据", ApiException.Kind.STRUCTURE)
        if (video.optString("series_id_str").ifBlank { video.optString("series_id") } != seriesId)
            throw ApiException("详情与请求剧集不符", ApiException.Kind.STRUCTURE)
        val rows = video.optJSONArray("video_list") ?: throw ApiException("新版详情无分集", ApiException.Kind.STRUCTURE)
        val episodes = ArrayList<DirectClient.SeriesEpisode>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: throw ApiException("详情分集格式异常", ApiException.Kind.STRUCTURE)
            val vid = row.optString("vid")
            if (vid.isBlank()) throw ApiException("详情分集 ID 缺失", ApiException.Kind.STRUCTURE)
            val parent = row.optString("series_id_str").ifBlank { row.optString("series_id") }
            if (parent.isNotBlank() && parent != seriesId)
                throw ApiException("详情混入其他剧集分集", ApiException.Kind.STRUCTURE)
            episodes += DirectClient.SeriesEpisode(
                index = row.optInt("vid_index", -1),
                vid = vid,
                durationSec = row.optInt("duration", 0),
                disabled = flag(row.opt("disable_play"))
            )
        }
        episodes.sortBy { it.index }
        if (episodes.isEmpty()) throw ApiException("新版详情分集为空", ApiException.Kind.STRUCTURE)
        // long: 禁播或缺集不能改变后续集号；同号重复和跨剧分集必须拒绝，避免错播。
        if (episodes.map { it.vid }.distinct().size != episodes.size || episodes.map { it.index }.distinct().size != episodes.size ||
            episodes.any { it.index < 1 })
            throw ApiException("详情分集编号异常", ApiException.Kind.STRUCTURE)
        val categories = DramaMetadata.categories(video)
        val secondary = DramaMetadata.labels(video.opt("secondary_infos"))
        val episodeCount = maxOf(video.optInt("episode_cnt", episodes.size), episodes.maxOf { it.index })
        val status = video.optInt("series_status", -1)
        val episodeText = DramaMetadata.text(video, "episode_right_text").ifBlank {
            when (status) { 1 -> "全${episodeCount}集"; 0 -> "更新至${episodeCount}集"; else -> "${episodeCount}集" }
        }
        return DirectClient.SeriesDetail(
            id = seriesId,
            title = video.optString("series_title").ifBlank { "短剧" },
            cover = video.optString("series_cover").ifBlank { null },
            episodes = episodeCount,
            playCount = video.optLong("series_play_cnt", 0),
            status = status,
            intro = video.optString("series_intro"),
            subTitles = (categories + secondary.filter { it.matches(Regex("第\\d+季")) }).distinct(),
            category = categories.joinToString(" · "),
            list = episodes,
            episodeText = episodeText,
            hotValue = DramaMetadata.detailHeat(video),
            score = DramaMetadata.detailScore(video),
            stats = DramaMetadata.detailStats(video),
            label = DramaMetadata.text(video.optJSONObject("video_tag_info"), "text"),
            roles = DramaMetadata.text(video, "role"),
            onlineDate = OnlineDates.parse(video),
            seasonIndex = video.optInt("season_index", 0).takeIf { it > 0 }
        )
    }

    fun chapters(seriesId: String, cancellation: TaskCancellation? = null): List<DirectClient.SeriesEpisode> =
        detail(seriesId, cancellation).list

    /** long: 上游禁播或缺失的集号不能压缩掉，否则第 N 集会串到下一条 vid。 */
    fun episodeVideoId(chapters: List<DirectClient.SeriesEpisode>, episode: Int): String {
        val row = chapters.singleOrNull { it.index == episode }
            ?: throw ApiException("该集不存在", ApiException.Kind.BUSINESS)
        if (row.disabled) throw ApiException("该集暂不可播放", ApiException.Kind.BUSINESS)
        return row.vid
    }

    fun seasons(seriesId: String, current: DirectClient.SeriesDetail? = null,
        cancellation: TaskCancellation? = null): List<SeriesAggregator.Season> {
        val params = linkedMapOf(
            "filter_ids" to seriesId, "book_id" to seriesId, "scene" to "10",
            "offset" to "0", "limit" to "0", "from" to "series_short_play_info"
        )
        val doc = call("/reading/bookapi/plan/v/", params, null, cancellation)
        val hits = ArrayList<SeriesAggregator.Season>()
        collectCards(doc.optJSONArray("data") ?: JSONArray(), hits)
        current?.let { detail ->
            if (hits.none { it.id == detail.id }) hits.add(0, SeriesAggregator.Season(
                detail.id, detail.title, SeriesAggregator.baseTitle(detail.title),
                SeriesAggregator.seasonNumber(detail.title), detail.episodes, "",
                detail.list.any { !it.disabled }, detail.cover, inSeriesOrder = false,
                onlineDate = detail.onlineDate, seasonIndex = detail.seasonIndex))
        }
        // long: plan 已明确关联关系，标题不同也属于系列；保留服务端顺序和禁播状态。
        return hits.distinctBy { it.id }
    }

    /**
     * long: 系列接口不带上线时间，按原项目做法从网页详情逐季读取 first_visible_time；
     * 单个失败不影响其它季，逐季回调便于界面即时刷新。
     */
    fun seasonOnlineDates(ids: List<String>, cancellation: TaskCancellation? = null,
        onDate: (String, String) -> Unit) {
        for (id in ids.distinct()) {
            if (cancellation?.isCancelled == true) return
            val date = runCatching { HongguoWeb.releaseDate(id) }.getOrNull() ?: continue
            if (cancellation?.isCancelled == true) return
            onDate(id, date)
            try {
                Thread.sleep(120)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            }
        }
    }

    /** long: 与 guoapp 取流一致：主身份 lane 失败换辅助身份，辅助失败轮换辅助设备重试一次，最后走旧签名链兼容兜底。 */
    fun playback(seriesId: String, videoId: String, quality: String = "1080p",
        cancellation: TaskCancellation? = null): Playback {
        require(quality in setOf("480p", "720p", "1080p"))
        val devices = registeredDevices ?: throw ApiException("设备身份尚未初始化", ApiException.Kind.OTHER)
        try {
            return appMediaPlayback(devices, videoId, quality, helper = false, cancellation)
        } catch (error: ApiException) {
            if (error.kind !in NO_MODEL) throw error
        }
        try {
            return appMediaPlayback(devices, videoId, quality, helper = true, cancellation)
        } catch (error: ApiException) {
            if (error.kind !in NO_MODEL) throw error
        }
        devices.ensure(cancellation, helper = true, rejected = devices.current(helper = true))
        try {
            return appMediaPlayback(devices, videoId, quality, helper = true, cancellation)
        } catch (error: ApiException) {
            if (error.kind !in NO_MODEL) throw error
        }
        return referencePlayback(videoId, quality, cancellation)
    }

    /** long: 单个设备身份先尝试两个 V5 入口，均空响应后才轮换，避免入口故障时无效注册。 */
    private fun appMediaPlayback(devices: GuoAppDevices, videoId: String, quality: String,
        helper: Boolean, cancellation: TaskCancellation?): Playback {
        val body = JSONObject()
            .put("biz_param", JSONObject()
                .put("detail_page_version", 0)
                .put("device_level", 3)
                .put("disable_digg_stat", false)
                .put("disable_video_relate_book", false)
                .put("need_all_video_definition", true)
                .put("need_mp4_align", false)
                .put("use_os_player", false)
                .put("use_server_dns", false)
                .put("video_platform", 1024))
            .put("mixed_video_id_map", JSONObject().put("1004", JSONArray().put(videoId)))
            .put("dr_scene", "player")
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        var identity = devices.ensure(cancellation, helper)
        var rotations = 0
        while (true) {
            try {
                val tabModel = try {
                    playbackVideoTabAt(identity, videoId, cancellation)
                } catch (error: ApiException) {
                    if (error.kind !in NO_MODEL) throw error
                    null
                }
                if (tabModel != null) {
                    try {
                        return parsePlayerModel(tabModel, videoId, quality)
                    } catch (error: ApiException) {
                        if (error.kind !in NO_MODEL) throw error
                        diagnosticLogger("route=video_tab_v5 result=fallback reason=structure target=playback_v5")
                    }
                }
                val doc = try {
                    playbackModelAt(PLAYBACK_PATH, identity, bytes, cancellation)
                } catch (error: ApiException) {
                    // long: video_tab 不可用时保留同身份双 player V5 入口，不套用旧签名。
                    if (error.kind != ApiException.Kind.EMPTY) throw error
                    cancellation?.check()
                    diagnosticLogger("route=playback_v5 result=fallback reason=empty target=multi_model_v5")
                    playbackModelAt(PLAYBACK_FALLBACK_PATH, identity, bytes, cancellation)
                }
                return parsePlayerModel(doc, videoId, quality)
            } catch (error: ApiException) {
                if (error.kind != ApiException.Kind.EMPTY || rotations >= DEVICE_ROTATIONS) throw error
                // long: 两个入口均为空才更换身份；业务拒绝不换号，避免无界重试掩盖接口错误。
                rotations++
                identity = devices.ensure(cancellation, helper, rejected = identity)
            }
        }
    }

    private fun playbackVideoTabAt(identity: GuoAppIdentity, videoId: String,
        cancellation: TaskCancellation?): JSONObject {
        awaitRequestSlot(cancellation)
        val signed = PlaybackV5.sign(PlaybackV5.VIDEO_TAB_HOST + PlaybackV5.VIDEO_TAB_PATH,
            PlaybackV5.videoTabQuery(identity, videoId), null, System.currentTimeMillis())
        val response = send(NativeSigner.Request(signed.url,
            signed.headers + mapOf("Accept" to "application/json", "User-Agent" to PlaybackV5.VIDEO_TAB_USER_AGENT), null), cancellation)
        val root = response.optJSONObject("data") ?: throw ApiException("video_tab 缺少 data", ApiException.Kind.STRUCTURE)
        val models = root.optJSONObject("video_model_data")
            ?: throw ApiException("video_tab 缺少 video_model_data", ApiException.Kind.STRUCTURE)
        val entry = models.optJSONObject(videoId)
            ?: throw ApiException("video_tab 未返回该分集", ApiException.Kind.STRUCTURE)
        return JSONObject().put("data", JSONObject().put("1004", JSONObject().put(videoId, entry)))
    }

    private fun playbackModelAt(path: String, identity: GuoAppIdentity, bytes: ByteArray,
        cancellation: TaskCancellation?): JSONObject {
        awaitRequestSlot(cancellation)
        val signed = PlaybackV5.sign(HOST_PLAYER + path,
            PlaybackV5.playbackQuery(identity.deviceId, identity.installId), bytes, System.currentTimeMillis())
        // long: 批量入口当前不接受带 Helios 的 V5 组合；沿用 Web 已验证修复，只省略此头。
        // 主入口保持完整签名，Medusa、时间戳与精确 body 摘要仍在每次请求前重新生成。
        val headers = if (path == PLAYBACK_FALLBACK_PATH) signed.headers - "X-Helios" else signed.headers
        return send(NativeSigner.Request(signed.url,
            headers + mapOf("Accept" to "application/json", "User-Agent" to PLAYBACK_UA), bytes), cancellation)
    }

    private fun parsePlayerModel(doc: JSONObject, videoId: String, quality: String): Playback {
        val data = doc.optJSONObject("data")
            ?: throw ApiException("播放模型缺少 data", ApiException.Kind.STRUCTURE)
        val bucket = data.optJSONObject("1004") ?: data
        val entry = bucket.optJSONObject(videoId)
            ?: throw ApiException("播放模型缺少该分集", ApiException.Kind.STRUCTURE)
        val raw = entry.opt("video_model")
        val model = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
                ?: runCatching { JSONObject(String(decode64(raw), Charsets.UTF_8)) }.getOrNull()
            else -> entry.takeIf { it.has("video_list") }
        } ?: throw ApiException("播放模型结构异常", ApiException.Kind.STRUCTURE)
        return GuoAppPlayback.parse(
            JSONObject().put("data", JSONObject().put("video_model", model)), qualityNumber(quality))
    }

    private fun parsePlayback(doc: JSONObject, quality: String): Playback {
        return GuoAppPlayback.parse(doc, qualityNumber(quality))
    }

    private fun referencePlayback(videoId: String, quality: String,
        cancellation: TaskCancellation?): Playback {
        val body = JSONObject()
            .put("biz_param", JSONObject().put("detail_page_version", 0).put("device_level", 3)
                .put("disable_digg_stat", false).put("need_all_video_definition", true)
                .put("need_mp4_align", false).put("use_os_player", false).put("use_server_dns", false)
                .put("video_platform", 1024))
            .put("mixed_video_id_map", JSONObject().put("1004", JSONArray().put(videoId)))
        val doc = callAt(HOST_B, "/novel/player/multi_video_model/v1/", emptyMap(), body, cancellation)
        val model = fallbackModel(doc, videoId) ?: throw ApiException("兼容播放模型缺失", ApiException.Kind.STRUCTURE)
        if (model.has("status") && model.optInt("status") != 10)
            throw ApiException("兼容播放模型不可用", ApiException.Kind.BUSINESS)
        val fallbackUrl = unpackFallback(model.opt("fallback_api"), 0)
        val fallbackUri = runCatching { URI(fallbackUrl) }.getOrNull()
            ?: throw ApiException("兼容播放地址无效", ApiException.Kind.STRUCTURE)
        if (fallbackUri.scheme != "https" || fallbackUri.host != "vas-lf-x.snssdk.com" ||
            fallbackUri.port !in setOf(-1, 443) || fallbackUri.rawUserInfo != null ||
            fallbackUri.rawFragment != null || !fallbackUri.rawPath.orEmpty().startsWith("/video/fplay/"))
            throw ApiException("兼容播放地址不受支持", ApiException.Kind.STRUCTURE)
        val info = send(NativeSigner.Request(fallbackUrl, mapOf("Referer" to "https://novel.snssdk.com/", "User-Agent" to GuoAppProfile.USER_AGENT), null), cancellation)
        checkCodes(info)
        val videoInfo = info.optJSONObject("video_info") ?: throw ApiException("兼容资源缺少 video_info", ApiException.Kind.STRUCTURE)
        checkCodes(videoInfo)
        val data = videoInfo.optJSONObject("data") ?: throw ApiException("兼容资源缺少 data", ApiException.Kind.STRUCTURE)
        checkCodes(data)
        val rows = data.optJSONObject("video_list") ?: throw ApiException("兼容资源缺少清晰度", ApiException.Kind.STRUCTURE)
        val candidates = rows.keys().asSequence().mapNotNull { key -> rows.optJSONObject(key)?.let { key to it } }
            // long: BVC2 已由专用软解承接，兼容接口不能继续丢弃唯一可用的视频资源。
            .filter { (_, row) -> row.optString("main_url").isNotBlank() }
            .map { (key, row) ->
                val height = listOf("quality_desc", "definition", "height", "vheight", "quality")
                    .asSequence().map { qualityNumber(row.optString(it)) }.firstOrNull { it > 0 }
                    ?: qualityNumber(key)
                Triple(height, key, row)
            }.sortedByDescending { it.first }.toList()
        val wanted = qualityNumber(quality)
        val selected = candidates.firstOrNull { it.first in 1..wanted } ?: candidates.lastOrNull()
            ?: throw ApiException("兼容资源没有可播放清晰度", ApiException.Kind.STRUCTURE)
        var url = selected.third.optString("main_url").trim()
            .replace("\\/", "/").replace("\\u002F", "/", true).replace("\\u0026", "&", true).replace("&amp;", "&")
        val seed = data.optString("key_seed").trim()
        if (seed.isNotEmpty()) url = runCatching { NativeMediaCrypto.decryptUrl(url, decode64(seed)) }
            .getOrElse { throw ApiException("兼容媒体地址解密失败", ApiException.Kind.STRUCTURE) }
        else if (!url.startsWith("https://") && !url.startsWith("http://")) {
            url = runCatching { String(decode64(url), Charsets.UTF_8) }.getOrElse { throw ApiException("兼容媒体地址编码异常", ApiException.Kind.STRUCTURE) }
        }
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null)
            throw ApiException("兼容媒体地址不是安全 HTTPS", ApiException.Kind.STRUCTURE)
        val spade = selected.third.optString("spade_a").trim().ifBlank { null }
        if (spade != null) runCatching { NativeMediaCrypto.deriveKey(spade) }
            .getOrElse { throw ApiException("兼容媒体密钥格式异常", ApiException.Kind.STRUCTURE) }
        return Playback(url, spade != null, spade, selected.first,
            data.optDouble("video_duration", 0.0), candidates.map { if (it.first > 0) "${it.first}p" else it.second })
    }

    private fun fallbackModel(doc: JSONObject, videoId: String): JSONObject? {
        val data = doc.optJSONObject("data")
        val entry = data?.optJSONObject(videoId)
        val raw = data?.opt("video_model") ?: entry?.opt("video_model") ?: doc.opt("video_model")
        return when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> doc.takeIf { it.has("fallback_api") }
        }
    }

    private fun unpackFallback(value: Any?, depth: Int): String {
        if (depth > 4) throw ApiException("兼容播放地址结构过深", ApiException.Kind.STRUCTURE)
        return when (value) {
            is JSONObject -> unpackFallback(value.opt("fallback_api"), depth + 1)
            is JSONArray -> unpackFallback(value.opt(0), depth + 1)
            is String -> {
                val text = value.trim()
                when {
                    text.startsWith("{") -> unpackFallback(runCatching { JSONObject(text) }.getOrNull(), depth + 1)
                    text.startsWith("[") -> unpackFallback(runCatching { JSONArray(text) }.getOrNull(), depth + 1)
                    text.startsWith("https://") -> text
                    else -> runCatching { String(decode64(text), Charsets.UTF_8) }.getOrDefault("")
                }
            }
            else -> ""
        }.ifBlank { throw ApiException("兼容播放地址缺失", ApiException.Kind.STRUCTURE) }
    }

    private fun qualityNumber(value: String): Int =
        Regex("2160|1440|1080|720|576|540|480|360").find(value)?.value?.toIntOrNull()
            ?: mapOf("1920" to 1080, "1280" to 720, "1024" to 576, "854" to 480, "640" to 360)[value]
            ?: value.toIntOrNull() ?: 0

    private fun call(path: String, values: Map<String, String>, body: JSONObject?,
        cancellation: TaskCancellation?): JSONObject =
        callAt(GuoAppProfile.HOST, path, values, body, cancellation)

    private fun callAt(host: String, path: String, values: Map<String, String>, body: JSONObject?,
        cancellation: TaskCancellation?): JSONObject {
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        val devices = registeredDevices ?: throw ApiException("设备身份尚未初始化", ApiException.Kind.OTHER)
        var identity = devices.ensure(cancellation)
        var rotations = 0
        while (true) {
            awaitRequestSlot(cancellation)
            val request = GuoAppSigner().request(host + path, GuoAppProfile.query(identity) + values, bytes)
            try { return send(request, cancellation) }
            catch (error: ApiException) {
                // long: 与 guoapp 一致：空正文轮换注册新设备重试（最多 DEVICE_ROTATIONS 次）；业务拒绝不换号。
                if (error.kind != ApiException.Kind.EMPTY || rotations >= DEVICE_ROTATIONS) throw error
                rotations++
                identity = devices.ensure(cancellation, rejected = identity)
            }
        }
    }

    internal fun registerDevice(cancellation: TaskCancellation?): GuoAppIdentity {
        awaitRequestSlot(cancellation)
        val now = System.currentTimeMillis()
        val query = GuoAppProfile.device + mapOf("req_id" to java.util.UUID.randomUUID().toString(), "_rticket" to now.toString())
        val request = NativeSigner.Request(GuoAppProfile.REGISTER_URL + "?" + GuoAppProfile.encode(query),
            mapOf("User-Agent" to GuoAppProfile.USER_AGENT, "Accept" to "application/json", "Content-Type" to "application/json; charset=utf-8"),
            GuoAppProfile.registration(now))
        val result = send(request, cancellation)
        val identity = GuoAppIdentity(
            result.optString("device_id_str").ifBlank { result.optString("device_id") },
            result.optString("install_id_str").ifBlank { result.optString("install_id") },
            result.optString("klink_egdi"), result.optString("device_token"))
        if (!identity.valid()) throw ApiException("设备注册未返回有效身份", ApiException.Kind.STRUCTURE)
        return identity
    }

    private val requestSlot = java.util.concurrent.locks.ReentrantLock()
    private var lastRequestNanos = 0L
    private fun awaitRequestSlot(cancellation: TaskCancellation?) {
        while (!requestSlot.tryLock(100, java.util.concurrent.TimeUnit.MILLISECONDS)) cancellation?.check()
        try {
            while (true) {
                cancellation?.check()
                val delay = 300_000_000L - (System.nanoTime() - lastRequestNanos)
                if (delay <= 0) break
                java.util.concurrent.TimeUnit.NANOSECONDS.sleep(minOf(delay, 50_000_000L))
            }
            lastRequestNanos = System.nanoTime()
        } finally { requestSlot.unlock() }
    }

    private fun send(request: NativeSigner.Request, cancellation: TaskCancellation?): JSONObject {
        val uri = URI(request.url)
        val route = when {
            uri.host == "vas-lf-x.snssdk.com" -> "fallback_content"
            uri.rawPath.endsWith(PlaybackV5.VIDEO_TAB_PATH) -> "video_tab_v5"
            uri.rawPath.endsWith("/novel/player/video_model/v1/") -> "playback_model"
            uri.rawPath.endsWith(PLAYBACK_PATH) -> "playback_v5"
            uri.rawPath.endsWith(PLAYBACK_FALLBACK_PATH) ->
                if (request.headers.keys.any { it.equals("X-Medusa", ignoreCase = true) }) "multi_model_v5" else "multi_model"
            uri.rawPath.contains("/search/") -> "search"
            uri.rawPath.contains("/plan/") -> "series"
            uri.rawPath.contains("/cell/change/") -> "ranking"
            uri.rawPath.contains("/video_detail/") || uri.rawPath.contains("/multi_video_detail/") -> "detail"
            uri.rawPath.contains("/device_register/") -> "device_register"
            uri.rawPath.contains("/homepage/") -> "home"
            uri.rawPath.contains("/category/") -> "category"
            else -> "api"
        }
        var opened: HttpURLConnection? = null
        var registration: java.io.Closeable? = null
        var deadline: java.util.concurrent.ScheduledFuture<*>? = null
        val started = System.nanoTime()
        var httpStatus: Int? = null
        var stage = "open_connection"
        fun logFailure(kind: ApiException.Kind, cause: Throwable?) {
            // long: 保留路由、阶段和异常类型用于区分 DNS/TLS/超时，不能把含签名 URL 的异常文案拼进日志。
            val elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            diagnosticLogger("route=$route result=error kind=$kind stage=$stage http=${httpStatus ?: 0} " +
                "elapsedMs=$elapsed cause=${cause?.javaClass?.simpleName ?: "none"}")
        }
        return try {
            cancellation?.check()
            val connection = openConnection(uri.toURL()).also { opened = it }
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = if (request.body == null) "GET" else "POST"
            request.headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            connection.setRequestProperty("Accept-Encoding", "identity")
            request.body?.let {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(it.size)
            }
            registration = cancellation?.onCancel { connection.disconnect() }
            deadline = requestTimer.schedule({ connection.disconnect() }, 35, java.util.concurrent.TimeUnit.SECONDS)
            stage = if (request.body == null) "connect" else "request_body"
            request.body?.let { connection.outputStream.use { output -> output.write(it) } }
            stage = "response_headers"
            val status = connection.responseCode
            httpStatus = status
            if (status !in 200..299) throw ApiException("新版接口 HTTP $status", ApiException.Kind.HTTP, httpStatus = status)
            stage = "response_body"
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    cancellation?.check()
                    if (System.nanoTime() - started > java.util.concurrent.TimeUnit.SECONDS.toNanos(35))
                        throw java.net.SocketTimeoutException("API response deadline exceeded")
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > 16 * 1024 * 1024) throw ApiException("新版响应过大", ApiException.Kind.STRUCTURE)
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (bytes.isEmpty()) throw ApiException("新版接口返回空正文", ApiException.Kind.EMPTY)
            stage = "parse"
            val doc = runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }
                .getOrElse { throw ApiException("新版接口返回非 JSON", ApiException.Kind.STRUCTURE) }
            checkCodes(doc)
            diagnosticLogger("route=$route result=ok http=$status bytes=${bytes.size} elapsedMs=" +
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started))
            doc
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            logFailure(e.kind, e.cause)
            throw e
        } catch (e: IOException) {
            cancellation?.check()
            logFailure(ApiException.Kind.NETWORK, e)
            throw ApiException("新版接口网络失败", ApiException.Kind.NETWORK, e, httpStatus)
        } finally {
            deadline?.cancel(false)
            registration?.close()
            opened?.disconnect()
        }
    }

    private fun checkCodes(doc: JSONObject) {
        val codes = ArrayList<Long>()
        for (key in listOf("code", "Code")) if (doc.has(key) && !doc.isNull(key)) {
            codes += doc.opt(key)?.toString()?.toLongOrNull()
                ?: throw ApiException("新版业务码格式异常", ApiException.Kind.BUSINESS)
        }
        for (key in listOf("BaseResp", "base_resp")) {
            if (!doc.has(key) || doc.isNull(key)) continue
            val base = doc.optJSONObject(key) ?: throw ApiException("新版状态对象格式异常", ApiException.Kind.BUSINESS)
            for (statusKey in listOf("StatusCode", "status_code")) if (base.has(statusKey) && !base.isNull(statusKey)) {
                codes += base.opt(statusKey)?.toString()?.toLongOrNull()
                    ?: throw ApiException("新版状态码格式异常", ApiException.Kind.BUSINESS)
            }
        }
        codes.firstOrNull { it != 0L }?.let { throw ApiException("新版接口业务失败($it)", ApiException.Kind.BUSINESS) }
    }

    private fun cards(value: Any): List<DirectClient.HomeDrama> {
        val found = LinkedHashMap<String, DirectClient.HomeDrama>()
        fun visit(node: Any?, depth: Int) {
            if (depth > 64) throw ApiException("新版卡片层级过深", ApiException.Kind.STRUCTURE)
            when (node) {
                is JSONObject -> {
                    node.optJSONArray("video_data")?.let { rows ->
                        for (i in 0 until rows.length()) {
                            val row = rows.optJSONObject(i) ?: continue
                            val id = row.optString("series_id")
                            if (!id.matches(Regex("[0-9]{1,24}")) || id in found) continue
                            found[id] = DirectClient.HomeDrama(
                                id = id,
                                title = row.optString("title").ifBlank { row.optString("series_title", id) },
                                episodes = row.optInt("episode_cnt", 0),
                                cover = row.optString("cover").ifBlank { row.optString("series_cover").ifBlank { null } },
                                score = row.optString("score"), playCount = row.optLong("play_count", 0),
                                tag = null, tagColor = null, subTitle = row.optString("video_desc"),
                                contentType = row.optInt("content_type", 0), hotValue = "",
                                category = row.optString("category"), rank = row.optInt("rank", 0)
                            )
                        }
                    }
                    for (key in node.keys()) visit(node.opt(key), depth + 1)
                    val lynx = node.optString("lynx_data")
                    if (lynx.startsWith("{")) runCatching { visit(JSONObject(lynx), depth + 1) }
                }
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
            }
        }
        visit(value, 0)
        return found.values.toList()
    }

    private fun collectCards(value: Any, out: MutableList<SeriesAggregator.Season>) {
        fun visit(node: Any?, depth: Int) {
            if (depth > 64) return
            when (node) {
                is JSONObject -> {
                    node.optJSONArray("video_data")?.let { rows ->
                        for (i in 0 until rows.length()) {
                            val row = rows.optJSONObject(i) ?: continue
                            val id = row.optString("series_id")
                            if (!id.matches(Regex("[0-9]{1,24}"))) continue
                            val title = row.optString("title", id)
                            val count = row.optInt("episode_cnt", 0)
                            // long: 未上线季可能只有“预告/预约”标签而没有可播放分集，播放状态以分集数为准。
                            val playable = count > 0 && !flag(row.opt("disable_play"))
                            out += SeriesAggregator.Season(id, title, SeriesAggregator.baseTitle(title),
                                SeriesAggregator.seasonNumber(title), count, "", playable,
                                row.optString("cover").ifBlank { null },
                                onlineDate = OnlineDates.parse(row),
                                seasonIndex = row.optInt("season_index", 0).takeIf { it > 0 })
                        }
                    }
                    for (key in node.keys()) visit(node.opt(key), depth + 1)
                    val lynx = node.optString("lynx_data")
                    if (lynx.startsWith("{")) runCatching { JSONObject(lynx) }.getOrNull()?.let { visit(it, depth + 1) }
                }
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
            }
        }
        visit(value, 0)
    }

    private fun flag(value: Any?): Boolean = value == true || value == 1 || value == 1L || value == "1" || value == "true"

    private val requestTimer = java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "native-api-deadline").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
}
