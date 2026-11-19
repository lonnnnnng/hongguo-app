package com.duanju.player.core.nativeapi

import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * long: 按官方版本对照探测，用于复现 MiniReel 0.4.7 的版本固定策略。
 * 仅显式设置 HG_MINIREEL_PROBE=1 时联网，报告只打印状态与结构，不保存签名与媒体地址。
 */
class MiniReelProfileProbeTest {

    @Test
    fun probeVersionProfile() {
        assumeTrue(System.getenv("HG_MINIREEL_PROBE") == "1")
        val versionName = System.getenv("HG_PROBE_VERSION_NAME") ?: "7.3.9.32"
        val versionCode = System.getenv("HG_PROBE_VERSION_CODE") ?: "73932"
        val raw = File("config/native-api-profile.json").readText()
        val patched = raw.replace("7.4.2.32", versionName).replace("74232", versionCode)
        val profile = NativeApiProfile.parse(patched.toByteArray())
        val previousProfile = NewApiClient.configuredProfile
        val previousLogger = NewApiClient.diagnosticLogger
        val previousDevices = NewApiClient.registeredDevices
        val state = File("build/reports/mini-reel/device-private.json")
        state.parentFile?.mkdirs()
        NewApiClient.registeredDevices = GuoAppDevices(
            { state.takeIf { it.isFile }?.readText()?.let(GuoAppDevices::decode) },
            { state.writeText(GuoAppDevices.encode(it)) },
            NewApiClient::registerDevice)
        NewApiClient.configuredProfile = profile
        NewApiClient.diagnosticLogger = { println("diag: $it") }
        val series = System.getenv("HONGGUO_PLAYBACK_SERIES") ?: "7702763145030290457"
        val video = System.getenv("HONGGUO_PLAYBACK_VIDEO") ?: "7702764976515075096"
        try {
            val playback = NewApiClient.playback(series, video, "1080p")
            println(
                "PROBE version=$versionName code=$versionCode sdk=${System.getenv("HG_SDK_ML")} " +
                    "result=OK definitions=${playback.definitions} encrypted=${playback.encrypted} " +
                    "urlLen=${playback.url.length} quality=${playback.quality}"
            )
        } catch (e: NewApiClient.ApiException) {
            println(
                "PROBE version=$versionName code=$versionCode sdk=${System.getenv("HG_SDK_ML")} " +
                    "result=FAIL kind=${e.kind} status=${e.httpStatus} message=${e.message}"
            )
        } catch (e: Exception) {
            println("PROBE version=$versionName code=$versionCode result=ERROR ${e::class.simpleName}: ${e.message}")
        } finally {
            NewApiClient.configuredProfile = previousProfile
            NewApiClient.diagnosticLogger = previousLogger
            NewApiClient.registeredDevices = previousDevices
        }
    }
}
