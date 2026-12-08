package com.duanju.player

import android.content.Context

object AppSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("duanju", Context.MODE_PRIVATE)

    fun autoNext(context: Context): Boolean = prefs(context).getBoolean("auto_next", true)
    fun setAutoNext(context: Context, value: Boolean) = prefs(context).edit().putBoolean("auto_next", value).apply()

    fun speed(context: Context): Float = prefs(context).getFloat("speed", 1f)
    fun setSpeed(context: Context, value: Float) = prefs(context).edit().putFloat("speed", value).apply()

    fun prefetchNext(context: Context): Boolean = prefs(context).getBoolean("prefetch_next", true)
    fun setPrefetchNext(context: Context, value: Boolean) = prefs(context).edit().putBoolean("prefetch_next", value).apply()

    fun backgroundPip(context: Context): Boolean = prefs(context).getBoolean("background_pip", true)
    fun setBackgroundPip(context: Context, value: Boolean) = prefs(context).edit().putBoolean("background_pip", value).apply()

    val downloadOptions = listOf(1, 2, 4, 8, 12, 16)
    fun downloadThreads(context: Context): Int = prefs(context).getInt("download_threads", 8).coerceIn(1, 16)
    fun setDownloadThreads(context: Context, value: Int) = prefs(context).edit().putInt("download_threads", value.coerceIn(1, 16)).apply()

    val cacheRetryOptions = listOf(0, 1, 2, 3, 5, 10)
    fun cacheRetryCount(context: Context): Int = prefs(context).getInt("cache_retry_count", 3).coerceIn(0, 10)
    fun setCacheRetryCount(context: Context, value: Int) = prefs(context).edit().putInt("cache_retry_count", value.coerceIn(0, 10)).apply()

    /** 主题模式：0 跟随系统 / 1 深色 / 2 浅色。 */
    const val THEME_FOLLOW_SYSTEM = 0
    const val THEME_DARK = 1
    const val THEME_LIGHT = 2

    fun themeMode(context: Context): Int = prefs(context).getInt("theme_mode", THEME_FOLLOW_SYSTEM)
    fun setThemeMode(context: Context, value: Int) = prefs(context).edit().putInt("theme_mode", value).apply()
}
