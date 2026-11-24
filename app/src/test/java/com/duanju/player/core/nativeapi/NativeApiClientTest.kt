package com.duanju.player.core.nativeapi

import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URI
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.After
import org.junit.Before
import org.junit.Test

class NativeApiClientTest {
    private val device = "1234567890123456789"
    private val install = "9876543210987654321"

    private var previousLogger: (String) -> Unit = {}
    private var previousProfile: NativeApiProfile? = null
    private var previousDevices: GuoAppDevices? = null
    private lateinit var testProfile: NativeApiProfile

    @Before fun silenceSafeDiagnostics() {
        previousLogger = NewApiClient.diagnosticLogger
        NewApiClient.diagnosticLogger = {}
        previousProfile = NewApiClient.configuredProfile
        testProfile = NativeApiProfile.parse(syntheticProfile().toString().toByteArray())
        NewApiClient.configuredProfile = testProfile
        previousDevices = NewApiClient.registeredDevices
        NewApiClient.registeredDevices = GuoAppDevices({ GuoAppDevices.State(GuoAppIdentity(device, install), null) }, {}, { GuoAppIdentity(device, install) })
    }

    @After fun restoreSafeDiagnostics() {
        NewApiClient.diagnosticLogger = previousLogger
        NewApiClient.configuredProfile = previousProfile
        NewApiClient.registeredDevices = previousDevices
    }

    @Test fun signedPostUsesExactBodyAndNewHeaders() {
        val body = "{\"video_id\":\"synthetic-vid\"}".toByteArray()
        val signer = NativeSigner({ 1_800_500_000_000L }, { 0.25 },
            mapOf("device_id" to device, "version_name" to "7.4.2.32"), "video", "app")
        val request = signer.sign("https://example.invalid/test", mapOf("device_id" to device), body)
        assertEquals(0, signer.branch(URI(request.url).rawQuery, body, 1_800_500_000))
        assertEquals("video", request.headers["User-Agent"])
        assertEquals(digest("MD5", body).hex().uppercase(), request.headers["x-ss-stub"])
        assertEquals("application/json; charset=UTF-8", request.headers["Content-Type"])
        assertEquals("1800500000", request.headers["x-khronos"])
        assertTrue(request.headers.containsKey("x-medusa"))
        assertTrue(request.headers.containsKey("x-helios"))
        assertTrue(request.headers["x-argus"] != null)
    }

    @Test fun apiNetworkFailuresPreserveCauseAndSafeStageDiagnostics() {
        val previous = NewApiClient.openConnection
        val logs = mutableListOf<String>()
        NewApiClient.diagnosticLogger = { logs += it }
        try {
            val openError = java.io.IOException("secret-url")
            NewApiClient.openConnection = { throw openError }
            val openFailure = org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.rankingPage() }
            org.junit.Assert.assertSame(openError, openFailure.cause)
            assertTrue(logs.last().contains("stage=open_connection"))
            for (error in listOf(java.net.UnknownHostException("secret-url"), java.net.SocketTimeoutException("secret-url"),
                javax.net.ssl.SSLHandshakeException("secret-url"))) {
                NewApiClient.openConnection = { url -> object : HttpURLConnection(url) {
                    override fun disconnect() = Unit
                    override fun connect() = Unit
                    override fun usingProxy() = false
                    override fun getResponseCode(): Int = throw error
                } }
                val failure = org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.rankingPage() }
                org.junit.Assert.assertSame(error, failure.cause)
                assertTrue(logs.last().contains("stage=response_headers"))
                assertTrue(logs.last().contains(error.javaClass.simpleName))
                assertFalse(logs.last().contains("secret-url"))
            }
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun primaryPlaybackUsesAvailableLowerQualityWithoutRejectingBvc2() {
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url -> FakeConnection(url, """{"code":0,"data":{"1004":{"v1":{"video_model":{"status":10,
            "video_list":[{"main_url":"https://cdn.invalid/480.mp4","video_meta":{"definition":"480p"}},
            {"main_url":"https://cdn.invalid/720.mp4","codec_type":"bytevc2","video_meta":{"definition":"720p"}}]}}}}}""") }
        try {
            val media = NewApiClient.playback("1", "v1")
            assertEquals(720, media.quality); assertEquals("https://cdn.invalid/720.mp4", media.url)
            assertEquals(480, NewApiClient.playback("1", "v1", "480p").quality)
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun homeAndSearchParseVersionedCardModels() {
        val seen = mutableListOf<URL>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            seen += url
            val payload = when {
                url.path.contains("landpage") -> """{"code":0,"data":{"video_data":[{"series_id":"12345","title":"首页短剧","cover":"https://img.invalid/a.jpg","episode_cnt":30}],"has_more":false}}"""
                else -> """{"code":0,"search_tabs":[{"tab_type":29,"data":[{"video_data":[{"series_id":"67890","title":"搜索短剧","cover":"https://img.invalid/b.jpg","episode_cnt":12}]}]}]}"""
            }
            FakeConnection(url, payload)
        }
        try {
            val home = NewApiClient.home()
            val search = NewApiClient.search("关键字")
            assertEquals("12345", home.items.single().id)
            assertEquals("https://img.invalid/a.jpg", home.items.single().cover)
            assertEquals("67890", search.single().id)
            assertEquals(0, search.single().rank)
            assertEquals("/reading/distribution/category/landpage/v/", seen[0].path)
            assertEquals("/reading/bookapi/search/tab/v/", seen[1].path)
            assertEquals("29", query(seen[1])["tab_type"])
            assertEquals("关键字", query(seen[1])["query"])
        } finally {
            NewApiClient.openConnection = previous
        }
    }

    @Test fun searchPaginationSignsOpaqueCursorAndRejectsCrossKeywordReuse() {
        val seen = mutableListOf<URL>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            seen += url
            FakeConnection(url, """{"code":0,"search_tabs":[{"tab_type":11,"data":[],"has_more":true,
                "next_offset":6,"search_id":"####11@opaque+session","passback":"6&token=opaque"}]}""")
        }
        try {
            val first = NewApiClient.searchPage(" 词 ")
            NewApiClient.searchPage("词", first.next)
            assertEquals("0", query(seen[0])["offset"])
            assertFalse(query(seen[0]).containsKey("search_id"))
            assertEquals("6", query(seen[1])["offset"])
            assertEquals("####11@opaque+session", query(seen[1])["search_id"])
            assertEquals("6&token=opaque", query(seen[1])["passback"])
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { NewApiClient.searchPage("别的词", first.next) }
            assertEquals(2, seen.size)
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun legacyCallerIdsCannotOverrideRegisteredIdentityForGetAndPost() {
        val seen = mutableListOf<FakeConnection>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            val payload = if (url.path.contains("search"))
                """{"code":0,"search_tabs":[{"tab_type":11,"data":[]}]}"""
            else """{"code":0,"data":{"video_data":{"series_id":"12345","video_list":[{"vid":"first","vid_index":1}]}}}"""
            FakeConnection(url, payload).also { seen += it }
        }
        try {
            NewApiClient.search("测试")
            NewApiClient.detail("12345")
            for (request in seen) {
                val query = query(request.url)
                assertEquals(GuoAppProfile.query(GuoAppIdentity(device, install)), query.filterKeys { it != "_rticket" && it in GuoAppProfile.query(GuoAppIdentity(device, install)) })
                assertEquals(GuoAppProfile.USER_AGENT, request.getRequestProperty("User-Agent"))
                assertTrue(query["_rticket"]!!.toLong() > 0)
                assertEquals(null, request.getRequestProperty("X-Medusa"))
                assertTrue(request.getRequestProperty("X-Argus").length > 200)
            }
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun incompleteOrInvalidProfileDoesNotExposeValues() {
        val invalid = listOf(
            syntheticProfile().apply { getJSONObject("device").remove("klink_egdi") },
            syntheticProfile().apply { getJSONObject("device").put("extra", "sensitive-placeholder") },
            syntheticProfile().put("user_agent", "sensitive-placeholder\r\ninvalid"),
            syntheticProfile().apply { getJSONObject("device").put("aid", "wrong") }
        )
        for (profile in invalid) {
            val error = org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                NativeApiProfile.parse(profile.toString().toByteArray())
            }
            assertEquals("新版 API 内置 profile 无效", error.message)
            assertEquals(null, error.cause)
        }
    }

    @Test fun missingDeviceStoreNeverFallsBackToBundledOrRandomIdentity() {
        val previous = NewApiClient.openConnection
        NewApiClient.registeredDevices = null
        NewApiClient.openConnection = { throw AssertionError("配置缺失时不应发出网络请求") }
        try {
            val error = org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) {
                NewApiClient.search("测试")
            }
            assertEquals("设备身份尚未初始化", error.message)
        } finally { NewApiClient.openConnection = previous }
    }

    private fun syntheticProfile(): JSONObject {
        val fields = JSONObject()
        NativeApiProfile.fields.forEach { fields.put(it, "synthetic") }
        fields.put("aid", "8662").put("version_code", "74232").put("version_name", "7.4.2.32")
            .put("device_id", "1111111111111111111").put("iid", "2222222222222222222")
        return JSONObject().put("schema", 1).put("device", fields).put("user_agent", "synthetic-profile-UA")
    }

    @Test fun detailAndPlaybackUseTypedBodiesAndDecodeModel() {
        val seen = mutableListOf<FakeConnection>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            val payload = if (url.path.contains("/video_detail/")) {
                """{"code":0,"BaseResp":{"StatusCode":0},"data":{"video_data":{"series_id":"12345","series_title":"测试剧","series_cover":"https://img.invalid/cover.jpg","episode_cnt":2,"episode_right_text":"全2集","series_status":1,"series_sub_title_list":["全2集","红果热度值1250万"],"hot_score":12500000,"followed_cnt":423456,"digg_cnt":23456,"video_tag_info":{"text":"爆剧"},"category_schema":[{"name":"玄幻"}],"secondary_infos":[{"content":"评分9.5"}],"video_list":[{"vid":"synthetic-vid","vid_index":1},{"vid":"second-vid","vid_index":2,"disable_play":true}]}}}"""
            } else {
                val model = JSONObject().put("status", 10).put("video_duration", 120.0)
                    .put("video_list", JSONArray().put(JSONObject()
                        .put("video_meta", JSONObject().put("definition", "1080p").put("codec_type", "bytevc1"))
                        .put("main_url", "https://cdn.invalid/video.mp4")
                        .put("encrypt_info", JSONObject().put("encrypt", true)
                            .put("encryption_method", "cenc-aes-ctr").put("spade_a", "synthetic-spade"))))
                JSONObject().put("code", 0).put("BaseResp", JSONObject().put("StatusCode", 0))
                    .put("data", if (url.path == PlaybackV5.VIDEO_TAB_PATH)
                        JSONObject().put("video_model_data", JSONObject().put("synthetic-vid",
                            JSONObject().put("video_model", model)))
                    else JSONObject().put("1004", JSONObject().put("synthetic-vid",
                        JSONObject().put("video_model", model)))).toString()
            }
            FakeConnection(url, payload).also { seen += it }
        }
        try {
            val detail = NewApiClient.detail("12345")
            val chapters = NewApiClient.chapters("12345")
            val playback = NewApiClient.playback("12345", "synthetic-vid")
            assertEquals("测试剧", detail.title)
            assertEquals("全2集", detail.episodeText)
            assertEquals("1250万热度", detail.hotValue)
            assertEquals("9.5", detail.score)
            assertEquals("爆剧", detail.label)
            assertTrue(detail.stats.any { it.contains("收藏") })
            assertTrue(detail.stats.any { it.contains("点赞") })
            assertEquals(listOf("玄幻"), detail.subTitles)
            assertEquals("synthetic-vid", NewApiClient.episodeVideoId(chapters, 1))
            org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.episodeVideoId(chapters, 2) }
            assertEquals("https://cdn.invalid/video.mp4", playback.url)
            assertEquals(1080, playback.quality)
            assertEquals("synthetic-spade", playback.spadeA)
            val detailBody = JSONObject(String(seen[0].body.toByteArray(), Charsets.UTF_8))
            assertEquals("12345", detailBody.getString("series_id"))
            assertEquals(setOf("series_id"), detailBody.keys().asSequence().toSet())
            val videoTab = seen.last()
            assertEquals(PlaybackV5.VIDEO_TAB_HOST.removePrefix("https://"), videoTab.url.host)
            assertEquals(PlaybackV5.VIDEO_TAB_PATH, videoTab.url.path)
            assertEquals("synthetic-vid", query(videoTab.url)["video_id"])
            assertEquals("73532", query(videoTab.url)["version_code"])
            assertEquals(0, videoTab.body.size())
            assertNotNull(videoTab.getRequestProperty("X-Helios"))
            assertEquals(null, videoTab.getRequestProperty("X-SS-STUB"))
        } finally {
            NewApiClient.openConnection = previous
        }
    }

    @Test fun rankingCarriesServerPaginationContextAndStopsWithoutIt() {
        val seen = mutableListOf<URL>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            seen += url
            val payload = if (query(url)["offset"] == "0") {
                """{"code":0,"data":{"cell_view":{"cell_data":[{"cell_id":"rank-cell","video_data":[{"series_id":"12345","title":"榜单短剧"}]}]},"has_more":true,"next_offset":10,"session_id":"synthetic-session","rank_version":"synthetic-version"}}"""
            } else """{"code":0,"data":{"cell_view":{"cell_data":[{"video_data":[{"series_id":"67890","title":"续页短剧"}]}]},"has_more":true,"next_offset":10}}"""
            FakeConnection(url, payload)
        }
        try {
            val selection = RankingSelection(panelFilter = "cate_37")
            val first = NewApiClient.rankingPage(selection)
            assertNotNull(first.next)
            val second = NewApiClient.rankingPage(selection, cursor = first.next)
            assertEquals(null, second.next)
            assertEquals(2, second.items.single().rank)
            val nextQuery = query(seen[1])
            assertEquals("10", nextQuery["offset"])
            assertEquals("synthetic-session", nextQuery["session_id"])
            assertEquals("synthetic-version", nextQuery["rank_version"])
            assertEquals("12345", nextQuery["filter_ids"])
            assertEquals("cate_37", query(seen[0])["panel_selected_items"])
            assertEquals("cate_37", nextQuery["panel_selected_items"])
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { NewApiClient.rankingPage(RankingSelection(), first.next) }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { NewApiClient.rankingPage(RankingSelection("human", "human_hot_play"), first.next) }
        } finally {
            NewApiClient.openConnection = previous
        }
    }

    @Test fun playbackFallsBackOnlyForEmptyOrIncompatiblePrimaryModel() {
        checkFallback("")
        checkFallback("""{"code":0,"data":{"1004":{"synthetic-vid":{"video_model":"invalid-model"}}}}""")
    }

    @Test fun compatibilityPlaybackRetainsBytevc2OnlyResource() {
        checkFallback("", "bytevc2")
        checkFallback("", "bvc2")
    }

    private fun checkFallback(primary: String, codec: String = "bytevc1") {
        val requests = mutableListOf<URL>()
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            requests += url
            val payload = when (url.path) {
                PlaybackV5.VIDEO_TAB_PATH -> ""
                "/novel/player/multi_video_model/player/v1/" -> primary
                "/novel/player/multi_video_model/v1/" -> JSONObject().put("code", 0).put("data", JSONObject().put("synthetic-vid",
                    JSONObject().put("video_model", JSONObject().put("status", 10)
                        .put("fallback_api", "https://vas-lf-x.snssdk.com/video/fplay/synthetic")))).toString()
                else -> JSONObject().put("code", 0).put("video_info", JSONObject().put("data",
                    JSONObject().put("video_list", JSONObject().put("1080p",
                        JSONObject().put("main_url", "https://cdn.invalid/fallback.mp4")
                            .put("codec_type", codec))))).toString()
            }
            // long: 同路径的新 V5 回退也为空时，才应进入既有旧签名兼容链。
            object : FakeConnection(url, payload) {
                override fun getInputStream() = if (url.path == "/novel/player/multi_video_model/v1/" &&
                    getRequestProperty("X-Medusa") != null) ByteArrayInputStream(byteArrayOf()) else super.getInputStream()
            }
        }
        try {
            val playback = NewApiClient.playback("12345", "synthetic-vid")
            assertEquals("https://cdn.invalid/fallback.mp4", playback.url)
            // long: 空正文先尝试同身份 V5 批量入口；三个 lane 耗尽后仍保留旧签名兼容链。
            val lanePaths = if (primary.isEmpty()) List(12) {
                listOf(PlaybackV5.VIDEO_TAB_PATH, "/novel/player/multi_video_model/player/v1/", "/novel/player/multi_video_model/v1/")
            }.flatten() else List(3) {
                listOf(PlaybackV5.VIDEO_TAB_PATH, "/novel/player/multi_video_model/player/v1/")
            }.flatten()
            assertEquals(lanePaths +
                listOf("/novel/player/multi_video_model/v1/", "/video/fplay/synthetic"),
                requests.map { it.path })
            assertEquals("api5-normal-sinfonlineb.fqnovel.com", requests[0].host)
            assertTrue(requests.subList(0, lanePaths.size).filter { it.path != PlaybackV5.VIDEO_TAB_PATH }
                .all { it.host == "api5-normal-sinfonlinea.fqnovel.com" })
            assertEquals("api5-normal-sinfonlineb.fqnovel.com", requests[lanePaths.size].host)
            assertEquals("vas-lf-x.snssdk.com", requests.last().host)
        } finally {
            NewApiClient.openConnection = previous
        }
    }

    @Test fun businessFailureDoesNotEnterCompatibilityFallback() {
        var requests = 0
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url ->
            requests++
            FakeConnection(url, """{"code":101116,"message":"synthetic rejection"}""")
        }
        try {
            try {
                NewApiClient.playback("12345", "synthetic-vid")
                throw AssertionError("业务失败必须立即返回")
            } catch (e: NewApiClient.ApiException) {
                assertEquals(NewApiClient.ApiException.Kind.BUSINESS, e.kind)
            }
            assertEquals(1, requests)
        } finally {
            NewApiClient.openConnection = previous
        }
    }

    @Test fun explicitSeriesRelationKeepsDifferentTitlesAndDisabledSeasons() {
        val previous = NewApiClient.openConnection
        NewApiClient.openConnection = { url -> FakeConnection(url,
            """{"code":0,"data":[{"video_data":[{"series_id":"1","title":"第一部","episode_cnt":20},{"series_id":"2","title":"独立副标题","episode_cnt":10,"disable_play":true}]}]}""") }
        try {
            val result = NewApiClient.seasons("1")
            assertEquals(listOf("1", "2"), result.map { it.id })
            assertTrue(result[0].playable)
            assertFalse(result[1].playable)
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun suggestionTransportEncodesQueryAndBoundsResponseSize() {
        val previous = NewApiClient.openConnection
        lateinit var connection: FakeConnection
        NewApiClient.openConnection = { url -> FakeConnection(url,
            """{"suggest_list":[{"name":"Drama","word_type":"short_play_name"}]}""").also { connection = it } }
        try {
            assertEquals(listOf("Drama"), NewApiClient.suggestions("Drama 路").map { it.name })
            assertEquals("Drama 路", query(connection.url)["query"])
            NewApiClient.openConnection = { url -> FakeConnection(url, "x".repeat(256 * 1024 + 1)) }
            assertTrue(NewApiClient.suggestions("Drama").isEmpty())
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun cancellingSuggestionRequestDisconnectsItsConnection() {
        val previous = NewApiClient.openConnection
        val entered = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        NewApiClient.openConnection = { url -> object : HttpURLConnection(url) {
            override fun connect() = Unit
            override fun disconnect() { disconnected.countDown() }
            override fun usingProxy() = false
            override fun getResponseCode(): Int {
                entered.countDown()
                if (!disconnected.await(3, TimeUnit.SECONDS)) throw IOException("wait timed out")
                throw IOException("connection disconnected")
            }
        } }
        val cancellation = com.duanju.player.core.TaskCancellation()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val result = executor.submit { NewApiClient.suggestions("Drama", cancellation) }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            cancellation.cancel()
            val failure = assertThrows(ExecutionException::class.java) { result.get(3, TimeUnit.SECONDS) }
            assertTrue(failure.cause is CancellationException)
            assertEquals(0L, disconnected.count)
        } finally {
            cancellation.cancel()
            executor.shutdownNow()
            NewApiClient.openConnection = previous
        }
    }

    @Test fun missingEpisodeDoesNotShiftLaterVideoAndMediaFailureDoesNotFallback() {
        val chapters = listOf(com.duanju.player.core.DirectClient.SeriesEpisode(1, "first", 0, false),
            com.duanju.player.core.DirectClient.SeriesEpisode(3, "third", 0, false))
        assertEquals("third", NewApiClient.episodeVideoId(chapters, 3))
        org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.episodeVideoId(chapters, 2) }
        val previous = NewApiClient.openConnection
        var count = 0
        NewApiClient.openConnection = { url ->
            count++
            val payload = if (url.path == PlaybackV5.VIDEO_TAB_PATH)
                """{"code":0,"data":{"video_model_data":{"first":{"video_model":{"status":10,"video_list":[]}}}}}"""
            else """{"code":0,"data":{"1004":{"first":{"video_model":{"status":10,"video_list":[]}}}}}"""
            FakeConnection(url, payload)
        }
        try {
            val error = org.junit.Assert.assertThrows(NewApiClient.ApiException::class.java) {
                NewApiClient.playback("1", "first")
            }
            assertEquals(NewApiClient.ApiException.Kind.MEDIA, error.kind)
            assertEquals(1, count)
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun emptyResponseRotatesDevicesUpToLimitAndRegeneratesBodyBoundSignatures() {
        val previous = NewApiClient.openConnection
        var registrations = 0
        NewApiClient.registeredDevices = GuoAppDevices({ GuoAppDevices.State(GuoAppIdentity(device, install), null) }, {}, {
            registrations++
            GuoAppIdentity("3456789012345678", "4567890123456789")
        })
        val seen = mutableListOf<FakeConnection>()
        NewApiClient.openConnection = { url -> FakeConnection(url,
            if (seen.isEmpty()) "" else """{"code":0,"data":{"video_data":{"series_id":"12345","episode_cnt":1,"video_list":[{"vid":"first","vid_index":1}]}}}""")
            .also { seen += it } }
        try {
            assertEquals(1, NewApiClient.detail("12345").list.size)
            assertEquals(1, registrations)
            assertEquals(device, query(seen[0].url)["device_id"])
            assertEquals("3456789012345678", query(seen[1].url)["device_id"])
            for (request in seen) assertEquals(digest("MD5", request.body.toByteArray()).hex().uppercase(), request.getRequestProperty("X-SS-STUB"))
            NewApiClient.openConnection = { url -> FakeConnection(url, "") }
            assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.detail("12345") }
            // long: 轮换上限与 guoapp 一致为 3：首请求 + 3 次换号重试后必须失败。
            assertEquals(4, registrations)
        } finally { NewApiClient.openConnection = previous }
    }

    @Test fun sparseResponseKeepsRealEpisodeNumbersAndRejectsForeignOrDuplicateRows() {
        val previous = NewApiClient.openConnection
        var rows = """[{"vid":"first","vid_index":1},{"vid":"third","vid_index":3}]"""
        NewApiClient.openConnection = { url -> FakeConnection(url,
            """{"code":0,"data":{"video_data":{"series_id":"12345","episode_cnt":3,"video_list":$rows}}}""") }
        try {
            val detail = NewApiClient.detail("12345")
            assertEquals(3, detail.episodes)
            assertEquals(listOf(1, 3), detail.list.map { it.index })
            assertEquals("third", NewApiClient.episodeVideoId(detail.list, 3))
            assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.episodeVideoId(detail.list, 2) }
            for (invalid in listOf(
                """[{"vid":"first","vid_index":1},{"vid":"second","vid_index":1}]""",
                """[{"vid":"first","vid_index":1,"series_id":"99999"}]""",
                """[{"vid":"first"}]""")) {
                rows = invalid
                assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.detail("12345") }
            }
        } finally { NewApiClient.openConnection = previous }
    }

    private fun query(url: URL): Map<String, String> = url.query.split('&').associate {
        val pair = it.split('=', limit = 2)
        java.net.URLDecoder.decode(pair[0], "UTF-8") to java.net.URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }

    private open class FakeConnection(url: URL, private val payload: String) : HttpURLConnection(url) {
        val body = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = body
        override fun getInputStream() = ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8))
        override fun getResponseCode() = 200
    }
}
