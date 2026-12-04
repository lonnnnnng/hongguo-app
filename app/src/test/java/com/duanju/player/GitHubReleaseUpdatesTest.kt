package com.duanju.player

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseUpdatesTest {
    private fun release(version: String = "0.1.62", assets: JSONArray = assets(version)): String = JSONObject()
        .put("tag_name", "v$version")
        .put("name", "v$version")
        .put("body", "修复问题")
        .put("html_url", "https://github.com/lonnnnnng/hongguo-app/releases/tag/v$version")
        .put("assets", assets)
        .toString()

    private fun assets(version: String) = JSONArray()
        .put(asset("hongguo-app-v$version-arm64-v8a.apk"))
        .put(asset("hongguo-app-v$version-armeabi-v7a.apk"))
        .put(asset("SHA256SUMS"))

    private fun asset(name: String) = JSONObject()
        .put("name", name)
        .put("size", 1024)
        .put("browser_download_url", "https://github.com/lonnnnnng/hongguo-app/releases/download/v0.1.62/$name")

    @Test fun selectsNewerApkForFirstSupportedDeviceAbi() {
        val result = GitHubReleaseUpdates.parse(release(), "0.1.61", listOf("armeabi-v7a", "arm64-v8a"))
        assertTrue(result is ReleaseCheck.Available)
        val update = (result as ReleaseCheck.Available).update
        assertEquals("0.1.62", update.version)
        assertEquals("hongguo-app-v0.1.62-armeabi-v7a.apk", update.apkName)
        assertEquals("https://github.com/lonnnnnng/hongguo-app/releases/download/v0.1.62/${update.apkName}", update.apkUrl)
        assertEquals("修复问题", update.notes)
    }

    @Test fun treatsSameOrOlderReleaseAsCurrent() {
        assertEquals(ReleaseCheck.Current("0.1.62"),
            GitHubReleaseUpdates.parse(release(), "0.1.62", listOf("arm64-v8a")))
        assertEquals(ReleaseCheck.Current("0.2.0"),
            GitHubReleaseUpdates.parse(release(), "0.2.0", listOf("arm64-v8a")))
    }

    @Test fun rejectsUnsupportedAbiAndInvalidReleaseAsset() {
        assertThrows(java.io.IOException::class.java) {
            GitHubReleaseUpdates.parse(release(), "0.1.61", listOf("x86_64"))
        }
        val bad = JSONArray().put(asset("hongguo-app-v0.1.62-arm64-v8a.apk")
            .put("browser_download_url", "https://github.com/lonnnnnng/hongguo-app/releases/download/v0.1.61/hongguo-app-v0.1.62-arm64-v8a.apk"))
        assertThrows(java.io.IOException::class.java) {
            GitHubReleaseUpdates.parse(release(assets = bad), "0.1.61", listOf("arm64-v8a"))
        }
    }

    @Test fun rejectsMalformedLatestTag() {
        assertThrows(java.io.IOException::class.java) {
            GitHubReleaseUpdates.parse(release(version = "latest"), "0.1.61", listOf("arm64-v8a"))
        }
    }
}
