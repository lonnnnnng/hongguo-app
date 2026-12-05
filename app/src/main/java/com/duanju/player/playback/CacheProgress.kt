package com.duanju.player.playback

internal data class CacheProgress(
    val id: String, val title: String, val cached: Int = 0, val total: Int = 0,
    val failed: Int = 0, val phase: Phase = Phase.QUEUED
) {
    enum class Phase { QUEUED, LOADING, RUNNING, PAUSED, DONE, FAILED, CANCELLED }
    val active: Boolean get() = phase in listOf(Phase.QUEUED, Phase.LOADING, Phase.RUNNING)
    val label: String get() = when (phase) {
        Phase.QUEUED -> "等待缓存"
        Phase.LOADING -> "准备缓存"
        Phase.RUNNING -> "缓存中 $cached/$total"
        Phase.PAUSED -> "已暂停 · 继续"
        Phase.DONE -> "已缓存 $cached 集"
        Phase.FAILED -> if (total == 0) "缓存失败 · 重试" else "已缓存 $cached/$total · 重试"
        Phase.CANCELLED -> "缓存已停止"
    }
}
