package com.duanju.player.core.nativeapi

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * long: 复刻 7.0.5.32 官方 App 的成功请求（reading.snssdk.com），
 * 只把签名层换成我们的实现，用于判断服务端是否接受 v3 签名。
 * 仅打印状态与长度，不保存签名与媒体地址。
 */
class Tab70532ProbeTest {

    @Test
    fun replayCapturedTab() {
        assumeTrue(System.getenv("HG_TAB70532_PROBE") == "1")
        val urlFile = File(System.getenv("HG_PROBE_URL_FILE") ?: "/tmp/probe70532_url.txt")
        assumeTrue(urlFile.isFile)
        val captured = urlFile.readText().trim()
        val base = captured.substringBefore('?')
        val query = captured.substringAfter('?', "")
        val params = linkedMapOf<String, String>()
        query.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', "")
            if (key != "ts" && key != "_rticket") params[key] = value
        }
        val profile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
        val device = profile.device + mapOf(
            "device_id" to (params["device_id"] ?: profile.device.getValue("device_id")),
            "version_name" to (params["version_name"] ?: profile.device.getValue("version_name"))
        )
        val signer = NativeSigner(device = device, videoUa = profile.userAgent, appUa = profile.userAgent)
        val request = signer.sign(base, params, null)
        val connection = URL(request.url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 10000
            connection.readTimeout = 20000
            request.headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            connection.setRequestProperty("lc", "101")
            connection.setRequestProperty("x-reading-request", "${System.currentTimeMillis()}-${(Math.random() * 2147483647).toInt()}")
            connection.setRequestProperty("x-vc-bdturing-sdk-version", "4.0.3.cn")
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.readBytes() ?: ByteArray(0)
            val text = bytes.toString(Charsets.UTF_8)
            val head = text.take(160).replace('\n', ' ')
            println(
                "TAB70532 sdk=${System.getenv("HG_SDK_ML")} code=${System.getenv("HG_SDK_CODE")} " +
                    "license=${System.getenv("HG_LICENSE")} status=$status bytes=${bytes.size} head=$head"
            )
        } finally {
            connection.disconnect()
        }
    }
}
