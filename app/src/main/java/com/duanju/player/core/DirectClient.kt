package com.duanju.player.core

import java.io.File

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
        val list: List<SeriesEpisode>,
        val episodeText: String = "",
        val hotValue: String = "",
        val score: String = "",
        val stats: List<String> = emptyList(),
        val label: String = "",
        val roles: String = "",
        /** long: 详情返回的上线日期 yyyy-MM-dd；接口未给出时为 null。 */
        val onlineDate: String? = null,
        /** long: 详情返回的 season_index，用于跨季接续排序。 */
        val seasonIndex: Int? = null
    )

    /** long: 播放前读取缓存 MP4 宽高，减少切集时容器高度跳变；解析失败交给播放器首帧回调。 */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun probeSize(file: File): Pair<Int, Int>? = com.duanju.player.playback.CachedVideoSize.probe(file)
}
