package com.duanju.player

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

internal data class ReleaseUpdate(
    val version: String,
    val title: String,
    val notes: String,
    val releaseUrl: String,
    val apkName: String,
    val apkUrl: String
)

internal sealed interface ReleaseCheck {
    data class Current(val version: String) : ReleaseCheck
    data class Available(val update: ReleaseUpdate) : ReleaseCheck
}

/** long: 仓库公开后通过 GitHub 官方 latest Release API 检查更新，不在客户端携带访问令牌。 */
internal object GitHubReleaseUpdates {
    private const val API_URL = "https://api.github.com/repos/lonnnnnng/hongguo-app/releases/latest"
    private const val RELEASE_DOWNLOAD_PREFIX = "https://github.com/lonnnnnng/hongguo-app/releases/download/"
    private val versionPattern = Regex("^v?(\\d+(?:\\.\\d+){1,3})$")

    fun check(currentVersion: String, supportedAbis: List<String>): ReleaseCheck {
        val connection = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "HongguoApp/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("GitHub 返回 HTTP ${connection.responseCode}")
            }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > 1_048_576) throw IOException("Release 信息过大")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return parse(String(bytes, Charsets.UTF_8), currentVersion, supportedAbis)
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(json: String, currentVersion: String, supportedAbis: List<String>): ReleaseCheck {
        val release = JSONObject(json)
        val tag = release.optString("tag_name")
        val version = versionPattern.matchEntire(tag)?.groupValues?.get(1)
            ?: throw IOException("最新 Release 的版本号格式无效")
        if (compareVersions(version, currentVersion) <= 0) return ReleaseCheck.Current(currentVersion)

        val assets = release.optJSONArray("assets") ?: throw IOException("最新 Release 没有 APK 资产")
        val selected = supportedAbis.firstNotNullOfOrNull { abi ->
            if (abi !in SUPPORTED_ABIS) return@firstNotNullOfOrNull null
            val expectedName = "hongguo-app-v$version-$abi.apk"
            (0 until assets.length()).asSequence()
                .mapNotNull { assets.optJSONObject(it) }
                .firstOrNull { it.optString("name") == expectedName }
                ?.let { asset ->
                    val url = asset.optString("browser_download_url")
                    val expectedUrl = "$RELEASE_DOWNLOAD_PREFIX$tag/$expectedName"
                    if (url != expectedUrl || asset.optLong("size") <= 0) {
                        throw IOException("APK 下载地址无效")
                    }
                    expectedName to url
                }
        } ?: throw IOException("最新版本没有适配此设备的 APK")

        val releaseUrl = release.optString("html_url")
        if (releaseUrl != "https://github.com/lonnnnnng/hongguo-app/releases/tag/$tag") {
            throw IOException("Release 页面地址无效")
        }
        return ReleaseCheck.Available(
            ReleaseUpdate(version, release.optString("name").ifBlank { "v$version" },
                release.optString("body").trim().take(2400), releaseUrl, selected.first, selected.second)
        )
    }

    private fun compareVersions(left: String, right: String): Int {
        val a = versionPattern.matchEntire(left)?.groupValues?.get(1)?.split('.')
            ?: throw IOException("当前版本号格式无效")
        val b = versionPattern.matchEntire(right)?.groupValues?.get(1)?.split('.')
            ?: throw IOException("当前版本号格式无效")
        for (index in 0 until maxOf(a.size, b.size)) {
            val compared = (a.getOrNull(index)?.toIntOrNull() ?: 0).compareTo(b.getOrNull(index)?.toIntOrNull() ?: 0)
            if (compared != 0) return compared
        }
        return 0
    }

    private val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")
}

internal object AppUpdateUi {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "app-update-check").apply { isDaemon = true }
    }

    fun check(activity: Activity) {
        val loading = AppDialog.Builder(activity).setIcon(R.drawable.ic_refresh)
            .setTitle("检查更新")
            .setMessage("正在读取最新版本…")
            .setCancelable(false)
            .setProgress(true)
            .show()
        executor.execute {
            val result = runCatching {
                GitHubReleaseUpdates.check(BuildConfig.VERSION_NAME, android.os.Build.SUPPORTED_ABIS.toList())
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                loading.dismiss()
                result.onSuccess { check ->
                    when (check) {
                        is ReleaseCheck.Current -> AppDialog.Builder(activity).setIcon(R.drawable.ic_refresh)
                            .setTitle("已是最新版本")
                            .setMessage("当前版本 v${check.version}")
                            .setPositiveButton("确定", null)
                            .show()
                        is ReleaseCheck.Available -> showAvailable(activity, check.update)
                    }
                }.onFailure {
                    AppDialog.Builder(activity).setIcon(R.drawable.ic_refresh)
                        .setTitle("暂时无法检查更新")
                        .setMessage("请检查网络后重试。\n\n${it.message.orEmpty().take(180)}")
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
        }
    }

    private fun showAvailable(activity: Activity, update: ReleaseUpdate) {
        val message = buildString {
            append("发现新版本 v${update.version}\n适配安装包：${update.apkName}\n\n")
            append(update.notes.ifBlank { "此版本暂无更新说明。" })
        }
        AppDialog.Builder(activity).setIcon(R.drawable.ic_refresh)
            .setTitle("${update.title} 可更新")
            .setMessage(message)
            .setPositiveButton("下载 APK") { _, _ -> open(activity, update.apkUrl) }
            .setNeutralButton("发行说明") { _, _ -> open(activity, update.releaseUrl) }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun open(activity: Activity, url: String) {
        runCatching {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(activity, "没有可打开下载链接的应用", Toast.LENGTH_LONG).show()
        }
    }
}
