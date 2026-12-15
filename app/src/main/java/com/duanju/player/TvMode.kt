package com.duanju.player

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.app.Activity
import android.view.View
import android.content.ContextWrapper

/** long: 桌面入口按系统设备类型分流，电视入口发起的播放始终沿用大屏操作。 */
object TvMode {
    const val EXTRA = "television"
    fun isTelevision(context: Context): Boolean =
        (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    fun enabled(context: Context, intent: Intent): Boolean = intent.getBooleanExtra(EXTRA, false) || isTelevision(context)

    // long: 手机和电视共用的页面只按入口确定方向，全屏和视频尺寸变化都不触发转屏。
    fun screenOrientation(television: Boolean): Int =
        if (television) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

    private fun activity(context: Context): Activity? = when (context) {
        is Activity -> context
        is ContextWrapper -> if (context.baseContext !== context) activity(context.baseContext) else null
        else -> null
    }
    fun isTelevisionView(view: View): Boolean = activity(view.context)?.let { enabled(it, it.intent) } ?: isTelevision(view.context)
    fun styleFocusable(view: View) {
        if (!isTelevisionView(view)) return
        view.isFocusable = true
        view.setBackgroundResource(R.drawable.bg_tv_focus)
    }
}
