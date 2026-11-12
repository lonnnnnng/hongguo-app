// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Xanerix/guoapp 62fb9d4 provider_hongguo_native_media.go.
package com.duanju.player.core.nativeapi

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/** long: 同一候选内的 URL、密钥和画质绑定，不能跨清晰度混用加密信息。 */
internal object GuoAppPlayback {
    fun parse(doc: JSONObject, wanted: Int): NewApiClient.Playback {
        val data = doc.optJSONObject("data") ?: fail("播放模型缺少 data", NewApiClient.ApiException.Kind.STRUCTURE)
        val raw = data.opt("video_model")
        val model = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull() ?: runCatching {
                JSONObject(String(decode64(raw), Charsets.UTF_8))
            }.getOrNull()
            else -> data.takeIf { it.has("video_list") }
        } ?: fail("播放模型结构异常", NewApiClient.ApiException.Kind.STRUCTURE)
        if (model.has("status") && model.optInt("status") != 10) fail("播放模型不可用", NewApiClient.ApiException.Kind.BUSINESS)
        val rows = when (val list = model.opt("video_list")) {
            is JSONArray -> (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            is JSONObject -> list.keys().asSequence().sorted().mapNotNull { list.optJSONObject(it) }.toList()
            else -> fail("播放模型无清晰度", NewApiClient.ApiException.Kind.STRUCTURE)
        }
        data class Candidate(val quality: Int, val codec: String, val urls: List<String>, val spade: String?, val encrypted: Boolean)
        val candidates = rows.mapNotNull { row ->
            val meta = row.optJSONObject("video_meta") ?: row
            val quality = Regex("[0-9]+").find(meta.optString("definition"))?.value?.toIntOrNull()
                ?: listOf(meta.optInt("vwidth"), meta.optInt("vheight")).filter { it > 0 }.minOrNull() ?: 0
            val urls = addresses(row)
            if (urls.isEmpty() || quality <= 0) return@mapNotNull null
            val info = row.optJSONObject("encrypt_info") ?: JSONObject()
            val spade = info.optString("spade_a").takeIf { it.isNotBlank() && it != "null" }
            val encrypted = spade != null || info.opt("encrypt")?.toString() in setOf("true", "1") || info.optString("encryption_method") == "cenc-aes-ctr"
            if (encrypted && (spade == null || info.optString("encryption_method").let { it.isNotBlank() && it != "cenc-aes-ctr" }))
                return@mapNotNull null
            Candidate(quality, meta.optString("codec_type").ifBlank { row.optString("codec_type") }, urls, spade, encrypted)
        }
        val available = candidates.filter { it.quality <= wanted }.ifEmpty {
            val lowest = candidates.minOfOrNull { it.quality }
            candidates.filter { it.quality == lowest }
        }
        // long: 同画质优先标准编码；BVC2 为唯一资源时继续交给现有软解链路。
        val selected = available.sortedWith(compareByDescending<Candidate> { it.quality }.thenBy {
            when (it.codec.lowercase()) { "h264", "avc1" -> 0; "hevc", "h265", "bytevc1" -> 1; "bytevc2", "bvc2" -> 2; else -> 1 }
        }).firstOrNull() ?: fail("播放模型没有兼容的媒体", NewApiClient.ApiException.Kind.MEDIA)
        return NewApiClient.Playback(selected.urls.first(), selected.encrypted, selected.spade, selected.quality,
            model.optDouble("video_duration", model.optDouble("duration", 0.0)),
            candidates.map { "${it.quality}p" }.distinct(), selected.urls.drop(1))
    }

    private fun addresses(row: JSONObject): List<String> {
        val result = linkedSetOf<String>()
        fun add(value: Any?) {
            when (value) {
                is JSONArray -> for (i in 0 until value.length()) add(value.opt(i))
                is String -> {
                    if (value.length > 8192) return
                    val url = value.trim().let { if (it.startsWith("https://")) it else runCatching { String(decode64(it), Charsets.UTF_8) }.getOrDefault("") }
                    val uri = runCatching { URI(url) }.getOrNull()
                    if (uri?.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null) result += url
                }
            }
        }
        listOf("main_url", "backup_url", "backup_url_1", "backup_url_2", "backup_urls", "url_list").forEach { add(row.opt(it)) }
        return result.toList()
    }

    private fun fail(message: String, kind: NewApiClient.ApiException.Kind): Nothing = throw NewApiClient.ApiException(message, kind)
}
