package com.duanju.player.core.nativeapi

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GuoAppPlaybackTest {
    private fun variant(url: String, quality: String, codec: String = "h264") = JSONObject()
        .put("main_url", url).put("video_meta", JSONObject().put("definition", quality).put("codec_type", codec))

    @Test fun base64ModelAndMappedVariantsKeepSameQualityBackupsAndPreferCompatibleCodec() {
        val avc = variant("https://cdn.invalid/720.mp4".toByteArray().base64(), "720p")
            .put("backup_urls", JSONArray().put("https://backup.invalid/720.mp4").put("https://cdn.invalid/720.mp4"))
        val model = JSONObject().put("status", 10).put("video_list", JSONObject()
            .put("a", variant("https://cdn.invalid/bvc.mp4", "720p", "bytevc2"))
            .put("b", variant("https://cdn.invalid/1080.mp4", "1080p"))
            .put("c", avc))
        val doc = JSONObject().put("data", JSONObject().put("video_model", model.toString().toByteArray().base64()))
        val media = GuoAppPlayback.parse(doc, 720)
        assertEquals(720, media.quality)
        assertEquals("https://cdn.invalid/720.mp4", media.url)
        assertEquals(listOf("https://backup.invalid/720.mp4"), media.alternatives)
        assertFalse(media.encrypted)
    }

    @Test fun directVideoListAndSpadeWithoutEncryptFlagStillRequireDecryption() {
        val row = variant("https://cdn.invalid/v.mp4", "1080p").put("encrypt_info", JSONObject().put("spade_a", "synthetic"))
        val media = GuoAppPlayback.parse(JSONObject().put("data", JSONObject().put("video_list", JSONArray().put(row))), 1080)
        assertTrue(media.encrypted)
        assertEquals("synthetic", media.spadeA)
        assertThrows(NewApiClient.ApiException::class.java) {
            GuoAppPlayback.parse(JSONObject().put("data", JSONObject().put("video_list", JSONArray().put(
                variant("https://user:pass@cdn.invalid/v.mp4", "720p")))), 1080)
        }
    }
}
