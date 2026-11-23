package com.duanju.player.core.nativeapi

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** long: 显式联网验收真实 Kotlin 取流与 Range/CENC 解密，不保存媒体 URL、身份和密钥。 */
class PlaybackRecoveryLiveAcceptanceTest {
    @Test fun failedSeriesResolveAndDecryptAtStartAndMidpoint() {
        assumeTrue(System.getenv("HONGGUO_PLAYBACK_RECOVERY_ACCEPTANCE") == "1")
        val devices = NewApiClient.registeredDevices
        val logger = NewApiClient.diagnosticLogger
        val folder = File("build/reports/playback-recovery").apply { mkdirs() }
        val report = JSONArray()
        val scratch = Files.createTempDirectory("hongguo-playback-recovery-").toFile()
        var registrations = 0
        try {
            NewApiClient.registeredDevices = GuoAppDevices({ null }, {}, {
                registrations++
                NewApiClient.registerDevice(it)
            })
            NewApiClient.diagnosticLogger = { println(it) }
            for (series in listOf("7709114780467858456", "7708355462780947518", "7705407023201913918")) {
                val detail = NewApiClient.detail(series)
                val episodes = detail.list.filterNot { it.disabled }
                assertTrue(episodes.size > 2)
                val baselineRegistrations = registrations
                for (episode in listOf(episodes.first(), episodes[episodes.size / 2], episodes.last())) {
                    val media = NewApiClient.playback(series, episode.vid)
                    assertEquals(1080, media.quality)
                    assertTrue(media.durationSec > 0)
                    assertTrue(media.url.startsWith("https://"))
                    if (media.encrypted) assertEquals(16, NativeMediaCrypto.deriveKey(checkNotNull(media.spadeA)).size)
                    val row = JSONObject().put("series", series).put("episode", episode.index)
                        .put("quality", media.quality).put("encrypted", media.encrypted)
                        .put("alternatives", media.alternatives.size)
                    NativeRemoteVideo(media.url, media.spadeA).use { remote ->
                        remote.prepare()
                        val first = remote.read(0, 65536)
                        assertEquals("ftyp", String(first, 4, 4, Charsets.US_ASCII))
                        assertEquals(65536, first.size)
                        assertEquals(65536, remote.read(remote.total / 2, 65536).size)
                        row.put("decryptedRangeBytes", first.size).put("totalBytes", remote.total)
                        // long: 可选 FFmpeg 只读临时解密文件验证两轨；完整视频在 finally 删除。
                        val ffmpeg = System.getenv("HONGGUO_PLAYBACK_RECOVERY_FFMPEG")
                        if (episode == episodes.first() && ffmpeg != null) {
                            val output = File(scratch, "$series.mp4")
                            output.outputStream().use { file ->
                                var offset = 0L
                                while (offset < remote.total) {
                                    val bytes = remote.read(offset, 1024 * 1024)
                                    assertTrue(bytes.isNotEmpty())
                                    file.write(bytes)
                                    offset += bytes.size
                                }
                            }
                            assertEquals(remote.total, output.length())
                            for (offset in listOf(0.0, media.durationSec / 2)) {
                                val log = File(scratch, "decode.log")
                                val process = ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-xerror",
                                    "-ss", offset.toString(), "-i", output.absolutePath,
                                    "-map", "0:v:0", "-map", "0:a:0", "-t", "3", "-f", "null", "-")
                                    .redirectErrorStream(true).redirectOutput(log).start()
                                try {
                                    assertTrue("local decode timed out", process.waitFor(45, TimeUnit.SECONDS))
                                    assertEquals("local decode failed", 0, process.exitValue())
                                    val details = log.readText()
                                    assertTrue(details.contains("Video:") && details.contains("Audio:"))
                                } finally { if (process.isAlive) process.destroyForcibly() }
                            }
                            row.put("fullDownloadAndDecode", true)
                            output.delete()
                        }
                    }
                    assertEquals("入口恢复不应重复注册身份", baselineRegistrations, registrations)
                    report.put(row)
                    println(row.toString())
                }
                val lower = NewApiClient.playback(series, episodes.first().vid, "720p")
                assertEquals(720, lower.quality)
                report.put(JSONObject().put("series", series).put("quality", lower.quality).put("requested", 720))
            }
        } finally {
            File(folder, "acceptance.json").writeText(report.toString(2))
            scratch.deleteRecursively()
            NewApiClient.registeredDevices = devices
            NewApiClient.diagnosticLogger = logger
        }
    }
}
