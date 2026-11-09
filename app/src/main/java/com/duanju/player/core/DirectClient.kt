package com.duanju.player.core

import android.content.Context
import java.io.File
import java.security.SecureRandom

/** long: 页面共用数据与本地媒体工具；网络请求统一由 NewApiClient 执行。 */
object DirectClient {

    data class HomeDrama(
        val id: String,
        val title: String,
        val episodes: Int,
        val cover: String?,
        val score: String,
        val playCount: Long,
        val tag: String?,
        val tagColor: String?,
        val subTitle: String,
        val contentType: Int,
        val hotValue: String,
        val category: String,
        val rank: Int
    )

    data class HomeFilter(val id: String, val name: String)

    data class HomeFilterGroup(val name: String, val items: List<HomeFilter>)

    data class HomePage(
        val items: List<HomeDrama>,
        val nextOffset: Int,
        val sessionId: String,
        val hasMore: Boolean,
        val filters: List<HomeFilter>,
        val filterGroups: List<HomeFilterGroup> = emptyList(),
        val rankVersion: String = "",
        val rankFilterIds: String = ""
    )

    data class SeriesEpisode(
        val index: Int,
        val vid: String,
        val durationSec: Int,
        val disabled: Boolean
    )

    data class SeriesDetail(
        val id: String,
        val title: String,
        val cover: String?,
        val episodes: Int,
        val playCount: Long,
        val status: Int,
        val intro: String,
        val subTitles: List<String>,
        val category: String,
        val list: List<SeriesEpisode>
    )

    private val random = SecureRandom()

    private fun deviceId(): String {
        val bytes = ByteArray(8)
        random.nextBytes(bytes)
        var v = 0L
        for (b in bytes) v = (v shl 8) or (b.toLong() and 0xFF)
        val positive = (v and Long.MAX_VALUE) % 8_000_000_000_000_000_000L
        return (1_000_000_000_000_000_000L + positive).toString()
    }

    // long: 保留调用层的本地身份；新版请求始终使用内置完整 profile，不用这些值覆盖它。
    fun identity(context: Context): Pair<String, String> {
        val prefs = context.getSharedPreferences("duanju", Context.MODE_PRIVATE)
        var dev = prefs.getString("direct_device", null)
        var ins = prefs.getString("direct_install", null)
        if (dev == null || ins == null) {
            dev = deviceId()
            ins = deviceId()
            prefs.edit().putString("direct_device", dev).putString("direct_install", ins).apply()
        }
        return dev to ins
    }

    /** long: 播放前读取缓存 MP4 宽高，减少切集时容器高度跳变；解析失败交给播放器首帧回调。 */
    fun probeSize(file: File): Pair<Int, Int>? = try {
        if (!file.exists() || file.length() == 0L) {
            null
        } else {
            val session = com.arthenica.ffmpegkit.FFprobeKit.getMediaInformation(file.absolutePath)
            val info = session?.getMediaInformation()
            val video = info?.getStreams()?.firstOrNull { it.getType() == "video" }
            val w = video?.getWidth() ?: 0L
            val h = video?.getHeight() ?: 0L
            if (w > 0 && h > 0) w.toInt() to h.toInt() else null
        }
    } catch (e: Exception) {
        android.util.Log.d("DirectClient", "probeSize 失败 ${file.name}: ${e.message}")
        null
    }
}
