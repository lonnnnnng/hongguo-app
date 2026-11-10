package com.duanju.player

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.flexbox.FlexboxLayout

/** long: 榜单与详情的统计标签随主题配色并自然换行，大字体下也不挤压内容。 */
internal object InfoBadges {
    fun render(box: FlexboxLayout, values: List<String>, label: String = "", neutral: Boolean = false) {
        box.removeAllViews()
        val context = box.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val labels = (listOf(label) + values).filter(String::isNotBlank).distinct()
        labels.forEach { value ->
            val special = value == label
            val foreground = when { special -> R.color.info_label_foreground; neutral -> R.color.app_on_surface_variant; else -> R.color.info_stat_foreground }
            val background = when { special -> R.color.info_label_background; neutral -> R.color.app_surface_strong; else -> R.color.info_stat_background }
            val view = TextView(context).apply {
                text = value
                textSize = 11f
                setTextColor(ContextCompat.getColor(context, foreground))
                this.background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(ContextCompat.getColor(context, background))
                }
                setPadding(dp(5), dp(2), dp(5), dp(2))
                // long: 标签仅说明统计信息，不伪装成收藏或点赞操作。
                isClickable = false
                isFocusable = false
            }
            box.addView(view, FlexboxLayout.LayoutParams(-2, -2).apply {
                marginEnd = dp(5)
                bottomMargin = dp(4)
                flexShrink = 1f
            })
        }
        box.visibility = if (labels.isEmpty()) View.GONE else View.VISIBLE
    }
}
