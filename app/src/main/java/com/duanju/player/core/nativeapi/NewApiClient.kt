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

/**
 * 7.4.2.32 接口客户端。
 *
 * long: 新接口的签名依赖最终 URL 和精确 body 字节；这里集中完成 profile 组装、单次序列化、
 * 状态码检查和响应解析，避免请求参数与参与签名的字节发生漂移。
 * 所有构建内置完整 profile，各接口使用同一身份，时间戳与签名仍按请求实时生成。
 */
object NewApiClient {
    private const val HOST_A = "https://api5-normal-sinfonlinea.fqnovel.com"
    private const val HOST_B = "https://api5-normal-sinfonlineb.fqnovel.com"
    internal var openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
    internal var diagnosticLogger: (String) -> Unit = { Log.w("NewApiClient", it) }
    @Volatile internal var configuredProfile: NativeApiProfile? = null

    /** long: 启动时读取随包配置；缺失或损坏即报错，避免其他机器悄悄换成未经验证的身份。 */
    fun configure(context: Context) {
        val bytes = try {
            context.assets.open("native-api-profile.json").use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= 64 * 1024) { "新版 API profile 超限" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: Exception) {
            error("新版 API 内置 profile 无法读取")
        }
        configuredProfile = NativeApiProfile.parse(bytes)
        Log.i("NewApiClient", "profile=bundled")
    }

    class Playback(
        val url: String,
        val encrypted: Boolean,
        val spadeA: String?,
        val quality: Int,
        val durationSec: Double,
        val definitions: List<String>
    )

    class ApiException(message: String, val kind: Kind = Kind.OTHER, cause: Throwable? = null,
        val httpStatus: Int? = null) : IOException(message, cause) {
        enum class Kind { EMPTY, HTTP, BUSINESS, STRUCTURE, MEDIA, NETWORK, OTHER }
    }

    fun home(deviceId: String, installId: String, cancellation: TaskCancellation? = null): DirectClient.HomePage {
        val doc = call("/reading/bookapi/bookmall/homepage/v/", mapOf("tab_type" to "26"), null,
            deviceId, installId, cancellation)
        val cells = doc.optJSONArray("data") ?: throw ApiException("新版首页缺少 data", ApiException.Kind.STRUCTURE)
        val items = cards(cells).ifEmpty { category(deviceId, installId, cancellation) }
        return DirectClient.HomePage(items, 0, "", false, emptyList(), emptyList())
    }

    private fun category(deviceId: String, installId: String, cancellation: TaskCancellation?): List<DirectClient.HomeDrama> {
        val selectItems = JSONObject()
            .put("category_dim_epoch", JSONArray())
            .put("online_time", JSONArray())
            .put("gender", JSONArray())
            .put("category_dim_role", JSONArray())
            .put("genre", JSONArray().put("short_play"))
            .put("sort", JSONArray())
            .put("category_dim_theme", JSONArray())
        val body = JSONObject()
            .put("filter_ids", "")
            .put("req_scene", "default")
            .put("offset", 0)
            .put("need_selector_panel", false)
            .put("limit", 18)
            .put("select_items", selectItems)
            .put("session_id", "")
            .put("req_type", "only_content")
            .put("client_req_type", 3)
        val doc = callAt(HOST_B, "/reading/distribution/category/landpage/v1/", emptyMap(), body,
            deviceId, installId, cancellation)
        return cards(JSONObject().put("video_data", doc.optJSONObject("data")?.optJSONArray("video_data") ?: JSONArray()))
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
        val doc = call("/reading/bookapi/bookmall/cell/change/v/", params, null, "", "", cancellation)
        val data = doc.optJSONObject("data") ?: throw ApiException("新版榜单缺少 data", ApiException.Kind.STRUCTURE)
        return RankingResponse.parse(data, selection, cursor)
    }

    fun search(keyword: String, deviceId: String, installId: String, cancellation: TaskCancellation? = null): List<DirectClient.HomeDrama> =
        searchPage(keyword, cancellation = cancellation).items.map { it.drama }

    fun searchPage(keyword: String, cursor: SearchCursor? = null, cancellation: TaskCancellation? = null): SearchPage {
        val q = keyword.trim()
        require(q.isNotEmpty() && q.length <= 100)
        require(cursor == null || (cursor.keyword == q && cursor.offset in 1..10000 &&
            cursor.searchId.isNotBlank() && cursor.passback.isNotBlank()))
        val params = linkedMapOf(
            "query" to q, "tab_type" to "11", "tab_name" to "store", "offset" to (cursor?.offset ?: 0).toString(),
            "count" to "20", "search_source" to "1", "clicked_content" to "page_search_button",
            "bookshelf_search_plan" to "4", "bookstore_tab" to "8"
        )
        cursor?.let {
            params["search_id"] = it.searchId
            params["passback"] = it.passback
        }
        return SearchResponse.parse(call("/reading/bookapi/search/tab/v/", params, null, "", "", cancellation), q, cursor)
    }

    fun detail(seriesId: String, deviceId: String, installId: String, cancellation: TaskCancellation? = null): DirectClient.SeriesDetail {
        val body = JSONObject()
            .put("series_id", seriesId)
            .put("biz_param", JSONObject().put("video_platform", 3).put("video_id_type", 1))
        val doc = call("/novel/player/multi_video_detail/v1/", emptyMap(), body,
            deviceId, installId, cancellation)
        val video = doc.optJSONObject("data")?.optJSONObject(seriesId)?.optJSONObject("video_data")
            ?: throw ApiException("新版详情无该剧数据", ApiException.Kind.STRUCTURE)
        val rows = video.optJSONArray("video_list") ?: throw ApiException("新版详情无分集", ApiException.Kind.STRUCTURE)
        val episodes = ArrayList<DirectClient.SeriesEpisode>(rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val vid = row.optString("vid")
            if (vid.isBlank()) continue
            episodes += DirectClient.SeriesEpisode(
                index = row.optInt("vid_index", i + 1),
                vid = vid,
                durationSec = row.optInt("duration", 0),
                disabled = flag(row.opt("disable_play"))
            )
        }
        episodes.sortBy { it.index }
        if (episodes.isEmpty()) throw ApiException("新版详情分集为空", ApiException.Kind.STRUCTURE)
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
            roles = DramaMetadata.text(video, "role")
        )
    }

    fun chapters(seriesId: String, deviceId: String, installId: String, cancellation: TaskCancellation? = null): List<DirectClient.SeriesEpisode> =
        detail(seriesId, deviceId, installId, cancellation).list

    /** long: 上游禁播或缺失的集号不能压缩掉，否则第 N 集会串到下一条 vid。 */
    fun episodeVideoId(chapters: List<DirectClient.SeriesEpisode>, episode: Int): String {
        val row = chapters.singleOrNull { it.index == episode }
            ?: throw ApiException("该集不存在", ApiException.Kind.BUSINESS)
        if (row.disabled) throw ApiException("该集暂不可播放", ApiException.Kind.BUSINESS)
        return row.vid
    }

    fun seasons(seriesId: String, deviceId: String, installId: String, current: DirectClient.SeriesDetail? = null,
        cancellation: TaskCancellation? = null): List<SeriesAggregator.Season> {
        val params = linkedMapOf(
            "filter_ids" to seriesId, "book_id" to seriesId, "scene" to "10",
            "offset" to "0", "limit" to "0", "from" to "series_short_play_info"
        )
        val doc = call("/reading/bookapi/plan/v/", params, null,
            deviceId, installId, cancellation)
        val hits = ArrayList<SeriesAggregator.Season>()
        collectCards(doc.optJSONArray("data") ?: JSONArray(), hits)
        current?.let { detail ->
            if (hits.none { it.id == detail.id }) hits.add(0, SeriesAggregator.Season(
                detail.id, detail.title, SeriesAggregator.baseTitle(detail.title),
                SeriesAggregator.seasonNumber(detail.title), detail.episodes, "",
                detail.list.any { !it.disabled }, detail.cover))
        }
        // long: plan 已明确关联关系，标题不同也属于系列；保留服务端顺序和禁播状态。
        return hits.distinctBy { it.id }
    }

    fun playback(seriesId: String, videoId: String, quality: String = "1080p",
        deviceId: String, installId: String, cancellation: TaskCancellation? = null): Playback {
        require(quality in setOf("480p", "720p", "1080p"))
        val body = JSONObject()
            .put("video_id", videoId)
            .put("series_id", seriesId)
            .put("biz_param", JSONObject()
                .put("video_platform", 3)
                .put("video_id_type", 0)
                .put("device_level", 3)
                .put("need_all_video_definition", true)
                .put("need_mp4_align", false)
                .put("use_os_player", false)
                .put("screen_width_px", "1080")
                .put("source", 2))
        return try {
            parsePlayback(call("/novel/player/video_model/v1/", emptyMap(), body, deviceId, installId, cancellation), quality)
        } catch (e: ApiException) {
            if (e.kind !in setOf(ApiException.Kind.EMPTY, ApiException.Kind.STRUCTURE)) throw e
            return referencePlayback(seriesId, videoId, quality, deviceId, installId, cancellation)
        }
    }

    private fun parsePlayback(doc: JSONObject, quality: String): Playback {
        val raw = doc.optJSONObject("data")?.opt("video_model")
        val model = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        } ?: throw ApiException("新版播放模型结构异常", ApiException.Kind.STRUCTURE)
        if (model.optInt("status", -1) != 10) throw ApiException("新版播放模型不可用", ApiException.Kind.BUSINESS)
        val rows = model.optJSONArray("video_list") ?: throw ApiException("新版播放模型无清晰度", ApiException.Kind.STRUCTURE)
        // long: 首选目标清晰度，缺失时使用不高于目标的最高档；不按编码过滤，BVC2 唯一资源仍需可播。
        val candidates = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optString("main_url").isNotBlank() }
            .map { qualityNumber(it.optJSONObject("video_meta")?.optString("definition").orEmpty()) to it }
            .filter { it.first > 0 }.sortedByDescending { it.first }
        val selected = (candidates.firstOrNull { it.first <= qualityNumber(quality) } ?: candidates.lastOrNull())?.second
            ?: throw ApiException("新版播放模型没有可播放清晰度", ApiException.Kind.MEDIA)
        var url = selected.optString("main_url").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = runCatching { String(decode64(url), Charsets.UTF_8) }.getOrNull().orEmpty()
        }
        val uri = runCatching { URI(url) }.getOrNull()
        if (uri?.scheme != "https" || uri.host.isNullOrBlank() || uri.rawUserInfo != null)
            throw ApiException("新版媒体地址不是安全 HTTPS", ApiException.Kind.MEDIA)
        val encryption = selected.optJSONObject("encrypt_info") ?: JSONObject()
        val encrypted = flag(encryption.opt("encrypt"))
        val spade = encryption.optString("spade_a").ifBlank { null }
        if (encrypted && (encryption.optString("encryption_method") != "cenc-aes-ctr" || spade == null))
            throw ApiException("新版媒体加密信息不完整", ApiException.Kind.MEDIA)
        val definition = selected.optJSONObject("video_meta")?.optString("definition").orEmpty()
        val height = Regex("(\\d{3,4})p").find(definition)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return Playback(url, encrypted, spade, height, model.optDouble("video_duration", 0.0),
            (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optJSONObject("video_meta")?.optString("definition") })
    }

    private fun referencePlayback(seriesId: String, videoId: String, quality: String, deviceId: String,
        installId: String, cancellation: TaskCancellation?): Playback {
        val body = JSONObject()
            .put("biz_param", JSONObject().put("detail_page_version", 0).put("device_level", 3)
                .put("disable_digg_stat", false).put("need_all_video_definition", true)
                .put("need_mp4_align", false).put("use_os_player", false).put("use_server_dns", false)
                .put("video_platform", 1024))
            .put("mixed_video_id_map", JSONObject().put("1004", JSONArray().put(videoId)))
        val doc = callAt(HOST_B, "/novel/player/multi_video_model/v1/", emptyMap(), body,
            deviceId, installId, cancellation)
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
        val info = send(NativeSigner.Request(fallbackUrl, mapOf("Referer" to "https://novel.snssdk.com/", "User-Agent" to requiredProfile().userAgent), null), cancellation)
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

    private fun requiredProfile(): NativeApiProfile = configuredProfile
        ?: throw ApiException("新版 API 内置 profile 尚未加载", ApiException.Kind.OTHER)

    private fun call(path: String, values: Map<String, String>, body: JSONObject?, deviceId: String,
        installId: String, cancellation: TaskCancellation?): JSONObject =
        callAt(HOST_A, path, values, body, deviceId, installId, cancellation)

    private fun callAt(host: String, path: String, values: Map<String, String>, body: JSONObject?, deviceId: String,
        installId: String, cancellation: TaskCancellation?): JSONObject {
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        // long: 保留调用层参数兼容旧入口，但新版请求只认整套内置身份，不混入旧随机 ID。
        val profile = requiredProfile()
        val device = profile.device
        val userAgent = profile.userAgent
        val request = NativeSigner(device = device, videoUa = userAgent, appUa = userAgent)
            .sign(host + path, device + values, bytes)
        return send(request, cancellation)
    }

    private fun send(request: NativeSigner.Request, cancellation: TaskCancellation?): JSONObject {
        val uri = URI(request.url)
        val route = when {
            uri.host == "vas-lf-x.snssdk.com" -> "fallback_content"
            uri.rawPath.endsWith("/novel/player/video_model/v1/") -> "playback_model"
            uri.rawPath.endsWith("/novel/player/multi_video_model/v1/") -> "multi_model"
            uri.rawPath.contains("/search/") -> "search"
            uri.rawPath.contains("/plan/") -> "series"
            uri.rawPath.contains("/cell/change/") -> "ranking"
            uri.rawPath.contains("/multi_video_detail/") -> "detail"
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
                            out += SeriesAggregator.Season(id, title, SeriesAggregator.baseTitle(title),
                                SeriesAggregator.seasonNumber(title), count, "", count > 0 && !flag(row.opt("disable_play")),
                                row.optString("cover").ifBlank { null })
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
