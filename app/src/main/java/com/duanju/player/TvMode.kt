package com.duanju.player

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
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
