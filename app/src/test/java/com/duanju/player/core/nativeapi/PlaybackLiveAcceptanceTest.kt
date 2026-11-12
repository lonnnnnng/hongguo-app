package com.duanju.player.core.nativeapi

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Assert.assertTrue

/** long: 仅显式启动时对照真实播放路由，报告不保存签名和媒体密钥。 */
class PlaybackLiveAcceptanceTest {
    @Test fun comparePlaybackHosts() {
        assumeTrue(System.getenv("HONGGUO_PLAYBACK_ACCEPTANCE") == "1")
        requireNotNull(System.getenv("HONGGUO_ORACLE_PORT")) { "HONGGUO_ORACLE_PORT is required" }
        val previousProfile = NewApiClient.configuredProfile
        val previousConnection = NewApiClient.openConnection
        val previousLogger = NewApiClient.diagnosticLogger
        val report = JSONArray()
        try {
            NewApiClient.configuredProfile = NativeApiProfile.parse(File("config/native-api-profile.json").readBytes())
            NewApiClient.diagnosticLogger = { println(it) }
            val series = System.getenv("HONGGUO_PLAYBACK_SERIES") ?: "7702763145030290457"
            val vid = System.getenv("HONGGUO_PLAYBACK_VIDEO") ?: "7702764976515075096"
            for (host in listOf("original", "oracle", "oracle:local-helios", "oracle:local-medusa-new", "oracle:local-medusa-old")) {
                val row = JSONObject().put("host", host).put("series", series).put("video", vid)
                NewApiClient.openConnection = { url ->
                    val target = if (host == "original" || host.startsWith("oracle")) url else URL(url.toString().replace(url.host, host))
                    var connection = target.openConnection() as HttpURLConnection
                    if (!host.startsWith("oracle")) connection else object : HttpURLConnection(target) {
                        private val output = java.io.ByteArrayOutputStream()
                        override fun connect() = connection.connect()
                        override fun disconnect() = connection.disconnect()
                        override fun usingProxy() = false
                        override fun getOutputStream(): java.io.OutputStream = output
                        override fun getResponseCode(): Int {
                            val bytes = output.toByteArray()
                            var signedTarget = target
                            val profile = checkNotNull(NewApiClient.configuredProfile)
                            if (host.startsWith("oracle:local-medusa-")) {
                                val licenseId = if (host == "oracle:local-medusa-old") "1588093228" else "646637794"
                                val branchSigner = NativeSigner(device = profile.device, medusaLicenseId = licenseId)
                                val aligned = oracleSignAligned(signedTarget, bytes, branchSigner)
                                signedTarget = aligned.first
                                val signed = aligned.second
                                val oracleTs = signed.getString("X-Khronos").toInt()
                                row.put("queryTs", queryValue(signedTarget, "ts")).put("oracleTs", oracleTs)
                                connection.disconnect()
                                connection = signedTarget.openConnection() as HttpURLConnection
                                sendSignedRequest(host, bytes, signedTarget, signed, profile, oracleTs, connection, row)
                                return connection.responseCode
                            }
                            val signed = oracleSign(signedTarget, bytes)
                            val oracleTs = signed.getString("X-Khronos").toInt()
                            row.put("queryTs", queryValue(signedTarget, "ts")).put("oracleTs", oracleTs)
                            sendSignedRequest(host, bytes, signedTarget, signed, profile, oracleTs, connection, row)
                            return connection.responseCode
                        }
                        private fun sendSignedRequest(host: String, bytes: ByteArray, signedTarget: URL,
                            signed: JSONObject, profile: NativeApiProfile, oracleTs: Int,
                            connection: HttpURLConnection, row: JSONObject) {
                            row.put("queryTs", queryValue(signedTarget, "ts")).put("oracleTs", oracleTs)
                            println("host=$host queryTime=${queryValue(signedTarget, "ts")} oracleTime=$oracleTs")
            connection.requestMethod = "POST"
                            connection.connectTimeout = 10000
                            connection.readTimeout = 20000
                            requestProperties.forEach { (key, values) ->
                                if (!(host.startsWith("oracle:local-medusa-") && key.equals("x-medusa", true)))
                                    connection.setRequestProperty(key, values.first())
                            }
                            val localSigner = NativeSigner(clock = { oracleTs * 1000L }, device = profile.device,
                                medusaLicenseId = if (host == "oracle:local-medusa-old") "1588093228" else "646637794")
                            signed.keys().forEach { key ->
                                when {
                                    host == "oracle" -> connection.setRequestProperty(key, signed.getString(key))
                                    host == "oracle:local-helios" && key.equals("X-Helios", true) -> Unit
                                    host.startsWith("oracle:local-medusa-") && key.equals("X-Medusa", true) -> Unit
                                    else -> connection.setRequestProperty(key, signed.getString(key))
                                }
                            }
                            if (host == "oracle:local-helios") connection.setRequestProperty("X-Helios", localSigner.helios(oracleTs))
                            if (host.startsWith("oracle:local-medusa-"))
                                connection.setRequestProperty("x-medusa", localSigner.medusa(signedTarget.toString(), bytes, oracleTs))
                            connection.doOutput = true
                            connection.outputStream.use { it.write(bytes) }
                        }
                        override fun getInputStream() = connection.inputStream
                        override fun getErrorStream() = connection.errorStream
                    }
                }
                try {
                    val media = NewApiClient.playback(series, vid, deviceId = "", installId = "")
                    row.put("ok", true).put("quality", media.quality).put("definitions", JSONArray(media.definitions))
                } catch (e: Exception) {
                    row.put("ok", false).put("error", e.message).put("kind", (e as? NewApiClient.ApiException)?.kind)
                }
                report.put(row)
            }
            assertTrue("Official signer oracle failed: $report", report.optJSONObject(1)?.optBoolean("ok") == true)
            assertTrue("Local Helios comparison failed: $report", report.optJSONObject(2)?.optBoolean("ok") == true)
            assertTrue("Local Medusa with current license failed: $report", report.optJSONObject(3)?.optBoolean("ok") == true)
        } finally {
            File("build/reports/playback-live/hosts.json").apply { parentFile?.mkdirs(); writeText(report.toString(2)) }
            NewApiClient.configuredProfile = previousProfile
            NewApiClient.openConnection = previousConnection
            NewApiClient.diagnosticLogger = previousLogger
        }
    }

    private fun oracleSign(url: URL, body: ByteArray): JSONObject {
        val source = JSONObject().put("x-ss-stub", digest("MD5", body).hex().uppercase())
        val rpc = URL("http://127.0.0.1:${System.getenv("HONGGUO_ORACLE_PORT")}/").openConnection() as HttpURLConnection
        rpc.requestMethod = "POST"
        rpc.doOutput = true
        rpc.outputStream.use { it.write(JSONObject().put("method", "sign")
            .put("args", JSONArray().put(url.toString()).put(source)).toString().toByteArray()) }
        return JSONObject(rpc.inputStream.bufferedReader().use { it.readText() }).getJSONObject("result")
    }

    private fun withTime(url: URL, ts: Int, ticket: Long): URL {
        val query = url.query.split('&').joinToString("&") { part ->
            when {
                part.startsWith("ts=") -> "ts=$ts"
                part.startsWith("_rticket=") -> "_rticket=$ticket"
                else -> part
            }
        }
        return URL(url.protocol, url.host, url.port, "${url.path}?$query", null)
    }

    private fun oracleSignAligned(url: URL, body: ByteArray, signer: NativeSigner): Pair<URL, JSONObject> {
        var base = url
        repeat(8) {
            val timestamp = oracleSign(base, body).getString("X-Khronos").toInt()
            val candidate = (0..127).asSequence()
                .map { offset -> withTime(base, timestamp, timestamp * 1000L + offset) }
                .firstOrNull { signer.branch(it.query, body, timestamp) == 0 }
            if (candidate != null) {
                val signed = oracleSign(candidate, body)
                val signedTimestamp = signed.getString("X-Khronos").toInt()
                if (signedTimestamp == timestamp && queryValue(candidate, "ts").toInt() == signedTimestamp)
                    return candidate to signed
                base = withTime(candidate, signedTimestamp, signedTimestamp * 1000L)
            } else {
                base = withTime(base, timestamp + 1, (timestamp + 1L) * 1000L)
            }
        }
        throw java.io.IOException("diagnostic timestamp alignment failed")
    }

    private fun queryValue(url: URL, name: String): String = url.query.split('&')
        .firstOrNull { it.substringBefore('=') == name }?.substringAfter('=', "")
        ?: throw java.io.IOException("diagnostic query parameter missing")

}
