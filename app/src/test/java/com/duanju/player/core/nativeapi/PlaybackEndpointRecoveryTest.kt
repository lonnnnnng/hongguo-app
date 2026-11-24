package com.duanju.player.core.nativeapi

import com.duanju.player.core.TaskCancellation
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PlaybackEndpointRecoveryTest {
    private val primary = "/novel/player/multi_video_model/player/v1/"
    private val fallback = "/novel/player/multi_video_model/v1/"
    private val videoTab = PlaybackV5.VIDEO_TAB_PATH
    private val identity = GuoAppIdentity("8001", "9001")
    private val previousConnection = NewApiClient.openConnection
    private val previousDevices = NewApiClient.registeredDevices
    private val previousLogger = NewApiClient.diagnosticLogger
    private val requests = mutableListOf<Connection>()
    private val logs = mutableListOf<String>()

    @Before fun configure() {
        NewApiClient.registeredDevices = GuoAppDevices({ GuoAppDevices.State(identity, null) }, {}, {
            throw AssertionError("入口回退成功前不应注册新设备")
        })
        NewApiClient.diagnosticLogger = { logs += it }
    }

    @After fun restore() {
        NewApiClient.openConnection = previousConnection
        NewApiClient.registeredDevices = previousDevices
        NewApiClient.diagnosticLogger = previousLogger
    }

    private fun model(codec: String = "hevc", nested: Boolean = true, episode: String = "episode", encoded: Boolean = false): String {
        val variants = JSONArray()
        for (quality in listOf(1080, 720, 480)) variants.put(JSONObject()
            .put("main_url", "https://media.invalid/$quality.mp4")
            .put("backup_url", "https://backup.invalid/$quality.mp4")
            .put("video_meta", JSONObject().put("definition", "${quality}p").put("codec_type", codec))
            .put("encrypt_info", JSONObject().put("spade_a", "synthetic-$quality")))
        val media = JSONObject().put("video_duration", 40).put("video_list", variants)
        val entry = JSONObject().put("video_model", if (encoded) media.toString().toByteArray().base64() else media)
        val episodes = JSONObject().put(episode, entry)
        return JSONObject().put("code", 0).put("data", if (nested) JSONObject().put("1004", episodes) else episodes).toString()
    }

    private fun install(response: (URL) -> String) {
        NewApiClient.openConnection = { url -> Connection(url, if (url.path == videoTab) "" else response(url)).also { requests += it } }
    }

    @Test fun emptyPrimaryUsesFreshV5SignatureAndSameIdentityBodyOnFallback() {
        NewApiClient.openConnection = { url -> object : Connection(url, model()) {
            // long: 复现批量入口对旧签名头组合返回空正文，必须省略 Helios 才能恢复。
            override fun getInputStream() = if (url.path == videoTab || url.path == primary || getRequestProperty("X-Helios") != null)
                ByteArrayInputStream(byteArrayOf()) else super.getInputStream()
        }.also { requests += it } }
        val media = NewApiClient.playback("series", "episode")
        assertEquals(listOf(videoTab, primary, fallback), requests.map { it.url.path })
        assertEquals(1080, media.quality)
        assertEquals("synthetic-1080", media.spadeA)
        assertEquals(listOf("https://backup.invalid/1080.mp4"), media.alternatives)
        assertArrayEquals(requests[1].body.toByteArray(), requests[2].body.toByteArray())
        val tabRequest = requests[0]
        val tabQuery = tabRequest.url.query.split('&').associate {
            it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals("api5-normal-sinfonlineb.fqnovel.com", tabRequest.url.host)
        assertEquals("GET", tabRequest.requestMethod)
        assertEquals("73532", tabQuery["version_code"])
        assertEquals("73532", tabQuery["manifest_version_code"])
        assertEquals("update_64", tabQuery["channel"])
        assertEquals("episode", tabQuery["video_id"])
        assertEquals("0", tabQuery["video_id_type"])
        assertEquals("1", tabQuery["device_level"])
        assertNotNull(tabRequest.getRequestProperty("X-Helios"))
        assertNotNull(tabRequest.getRequestProperty("X-Medusa"))
        assertNull(tabRequest.getRequestProperty("X-SS-STUB"))
        assertEquals(0, tabRequest.body.size())
        for (request in requests.drop(1)) {
            val query = request.url.query.split('&').associate {
                it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            assertEquals("api5-normal-sinfonlinea.fqnovel.com", request.url.host)
            assertEquals(identity.deviceId, query["device_id"])
            assertEquals(identity.installId, query["iid"])
            assertEquals("74332", query["version_code"])
            assertEquals("74332", query["manifest_version_code"])
            assertEquals("74332", query["update_version_code"])
            assertEquals("7.4.3.32", query["version_name"])
            assertEquals("POST", request.requestMethod)
            if (request.url.path == primary) assertNotNull(request.getRequestProperty("X-Helios"))
            else assertNull(request.getRequestProperty("X-Helios"))
            assertNotNull(request.getRequestProperty("X-Khronos"))
            assertNotNull(request.getRequestProperty("X-Medusa"))
            assertNull(request.getRequestProperty("X-Gorgon"))
            assertEquals(digest("MD5", request.body.toByteArray()).hex().uppercase(), request.getRequestProperty("X-SS-STUB"))
            val body = JSONObject(request.body.toString("UTF-8"))
            assertEquals("episode", body.getJSONObject("mixed_video_id_map").getJSONArray("1004").getString(0))
            assertTrue(body.getJSONObject("biz_param").getBoolean("need_all_video_definition"))
            assertEquals(3, body.getJSONObject("biz_param").getInt("device_level"))
        }
        assertNotEquals(requests[1].getRequestProperty("X-Medusa"), requests[2].getRequestProperty("X-Medusa"))
        assertTrue(logs.any { it.contains("target=multi_model_v5") })
        assertTrue(logs.any { it.contains("route=multi_model_v5 result=ok") })
        assertFalse(logs.any { it.contains("synthetic-") || it.contains("https://") || it.contains(identity.deviceId) })
    }

    @Test fun fallbackHonorsQualityAndKeepsBytevc2ResourcesForNativeDecoder() {
        for (codec in listOf("hevc", "bytevc2", "bvc2")) {
            install { if (it.path == primary) "" else model(codec, nested = false, encoded = true) }
            val media = NewApiClient.playback("series", "episode", "720p")
            assertEquals(720, media.quality)
            assertEquals("synthetic-720", media.spadeA)
            assertEquals("https://media.invalid/720.mp4", media.url)
            assertEquals(listOf("https://backup.invalid/720.mp4"), media.alternatives)
        }
    }

    @Test fun successfulPrimaryDoesNotCallFallback() {
        install { model() }
        assertEquals(1080, NewApiClient.playback("series", "episode").quality)
        assertEquals(listOf(videoTab, primary), requests.map { it.url.path })
    }

    @Test fun videoTabUsesUpstreamProfileAndResolvesExactEpisode() {
        val row = JSONObject(model(nested = false)).getJSONObject("data").getJSONObject("episode")
        val response = JSONObject().put("code", 0).put("data", JSONObject().put("video_model_data",
            JSONObject().put("episode", row))).toString()
        NewApiClient.openConnection = { url ->
            if (url.path != videoTab) error("player fallback must not run")
            Connection(url, response).also { requests += it }
        }
        val media = NewApiClient.playback("series", "episode", "720p")
        assertEquals(720, media.quality)
        assertEquals("https://media.invalid/720.mp4", media.url)
        assertEquals(listOf(videoTab), requests.map { it.url.path })
    }

    @Test fun onlyAfterBothEndpointsAreEmptyDoesDeviceRotationOccur() {
        var registrations = 0
        NewApiClient.registeredDevices = GuoAppDevices({ GuoAppDevices.State(identity, null) }, {}, {
            assertEquals(listOf(videoTab, primary, fallback), requests.map { it.url.path })
            registrations++
            GuoAppIdentity("8002", "9002")
        })
        install { if (it.query.contains("device_id=8001")) "" else model() }
        assertEquals(1080, NewApiClient.playback("series", "episode").quality)
        assertEquals(1, registrations)
        assertEquals(listOf(videoTab, primary, fallback, videoTab, primary), requests.map { it.url.path })
    }

    @Test fun cancellationAfterEmptyResponsePreventsFallbackAndRegistration() {
        val cancel = TaskCancellation()
        NewApiClient.openConnection = { url -> object : Connection(url, "") {
            override fun getInputStream() = super.getInputStream().also { cancel.cancel() }
        }.also { requests += it } }
        assertThrows(CancellationException::class.java) { NewApiClient.playback("series", "episode", cancellation = cancel) }
        assertEquals(1, requests.size)
    }

    @Test fun primaryHttpBusinessAndNetworkFailuresDoNotTryAnotherEndpoint() {
        for (status in listOf(403, 429, 500)) {
            requests.clear()
            NewApiClient.openConnection = { url -> Connection(url, "", status).also { requests += it } }
            val error = assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.playback("series", "episode") }
            assertEquals(NewApiClient.ApiException.Kind.HTTP, error.kind)
            assertEquals(status, error.httpStatus)
            assertEquals(1, requests.size)
        }
        requests.clear()
        install { """{"code":101116}""" }
        assertEquals(NewApiClient.ApiException.Kind.BUSINESS,
            assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.playback("series", "episode") }.kind)
        assertEquals(2, requests.size)
        requests.clear()
        NewApiClient.openConnection = { url -> object : Connection(url, "") {
            override fun getResponseCode(): Int = throw IOException("sensitive-url")
        }.also { requests += it } }
        assertEquals(NewApiClient.ApiException.Kind.NETWORK,
            assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.playback("series", "episode") }.kind)
        assertEquals(1, requests.size)
        assertFalse(logs.any { it.contains("sensitive-url") })
    }

    @Test fun fallbackBusinessErrorDoesNotRegisterOrUseLegacyFallback() {
        install { if (it.path == primary) "" else """{"BaseResp":{"StatusCode":101116}}""" }
        assertEquals(NewApiClient.ApiException.Kind.BUSINESS,
            assertThrows(NewApiClient.ApiException::class.java) { NewApiClient.playback("series", "episode") }.kind)
        assertEquals(listOf(videoTab, primary, fallback), requests.map { it.url.path })
    }

    private open class Connection(url: URL, private val payload: String, private val status: Int = 200) : HttpURLConnection(url) {
        val body = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = body
        override fun getInputStream() = ByteArrayInputStream(payload.toByteArray())
        override fun getResponseCode() = status
    }
}
