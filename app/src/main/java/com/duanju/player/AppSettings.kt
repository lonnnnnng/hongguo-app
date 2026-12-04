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

    /** 主题模式：0 跟随系统 / 1 深色 / 2 浅色。 */
    const val THEME_FOLLOW_SYSTEM = 0
    const val THEME_DARK = 1
    const val THEME_LIGHT = 2

    fun themeMode(context: Context): Int = prefs(context).getInt("theme_mode", THEME_FOLLOW_SYSTEM)
    fun setThemeMode(context: Context, value: Int) = prefs(context).edit().putInt("theme_mode", value).apply()
}
