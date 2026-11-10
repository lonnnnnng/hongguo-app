package com.duanju.player

import android.content.Context
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.duanju.player.core.nativeapi.RankingFilterGroup
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlin.math.min

/** long: 榜单筛选按接口给出的题材目录显示，保持当前榜型的单选语义并避免使用过期分类。 */
internal object RankingFilterSheet {
    fun show(context: Context, groups: List<RankingFilterGroup>, selectedFilter: String,
        onSelected: (String) -> Unit): BottomSheetDialog {
        val sheet = BottomSheetDialog(context)
        val content = LayoutInflater.from(context).inflate(R.layout.sheet_filters, null)
        val groupBox = content.findViewById<LinearLayout>(R.id.filter_groups)
        val itemBox = content.findViewById<LinearLayout>(R.id.filter_items)
        val itemScroll = content.findViewById<ScrollView>(R.id.filter_item_scroll)
        val groupScroll = content.findViewById<ScrollView>(R.id.filter_group_scroll)
        val body = content.findViewById<View>(R.id.filter_body)
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val selected = groups.flatMap { it.options }.firstOrNull { it.id == selectedFilter }
        content.findViewById<TextView>(R.id.filter_current).text = context.getString(
            R.string.home_filter_current, selected?.name ?: groups.flatMap { it.options }.firstOrNull { it.id.isEmpty() }?.name ?: "总榜")
        val screenHeightDp = context.resources.configuration.screenHeightDp.takeIf { it > 0 }
            ?: (context.resources.displayMetrics.heightPixels / density).toInt()
        body.layoutParams = body.layoutParams.apply {
            height = min(dp(360), dp((screenHeightDp - 220).coerceAtLeast(120)))
        }
        content.findViewById<View>(R.id.filter_reset).setOnClickListener {
            sheet.dismiss()
            onSelected("")
        }

        fun renderItems(group: RankingFilterGroup) {
            itemBox.removeAllViews()
            itemBox.addView(TextView(context).apply {
                text = group.name
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.home_filter_foreground))
                setPadding(dp(4), 0, 0, dp(10))
            })
            val columns = if (context.resources.configuration.screenWidthDp < 360 ||
                context.resources.configuration.fontScale > 1.2f) 2 else 3
            group.options.chunked(columns).forEach { chunk ->
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                chunk.forEach { option ->
                    val active = option.id == selectedFilter
                    val chip = TextView(context).apply {
                        text = option.name
                        textSize = 13f
                        gravity = Gravity.CENTER
                        maxLines = 2
                        minHeight = dp(48)
                        isSelected = active
                        tag = option.id
                        contentDescription = option.name + if (active) "，已选中" else ""
                        isClickable = true
                        isFocusable = true
                        // long: 可见背景内缩为紧凑标签，点击范围仍保留48dp，大字体时允许两行。
                        background = InsetDrawable(ContextCompat.getDrawable(context, R.drawable.bg_home_filter_option)!!.mutate(),
                            0, dp(6), 0, dp(6))
                        setPadding(dp(6), dp(9), dp(6), dp(9))
                        setTextColor(ContextCompat.getColor(context, if (active)
                            R.color.home_filter_selected_foreground else R.color.home_filter_foreground))
                        setOnClickListener { sheet.dismiss(); onSelected(option.id) }
                    }
                    row.addView(chip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(6)
                        bottomMargin = dp(2)
                    })
                }
                repeat(columns - chunk.size) {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = dp(6) })
                }
                itemBox.addView(row)
            }
            itemScroll.scrollTo(0, 0)
            itemBox.findViewWithTag<View>(selectedFilter)?.let { chip ->
                chip.post { chip.requestRectangleOnScreen(android.graphics.Rect(0, 0, chip.width, chip.height), false) }
            }
        }

        fun selectGroup(index: Int) {
            for (i in 0 until groupBox.childCount) {
                val tab = groupBox.getChildAt(i) as TextView
                val active = i == index
                tab.isSelected = active
                tab.setTextColor(ContextCompat.getColor(context, if (active)
                    R.color.home_filter_selected_foreground else R.color.home_filter_foreground))
                tab.setBackgroundResource(R.drawable.bg_home_filter_group)
                tab.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
            renderItems(groups[index])
        }

        groups.forEachIndexed { index, group ->
            groupBox.addView(TextView(context).apply {
                text = group.name
                textSize = 13f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(48)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                isClickable = true
                isFocusable = true
                setOnClickListener { selectGroup(index) }
            })
        }
        val initial = groups.indexOfFirst { group -> group.options.any { it.id == selectedFilter } }.coerceAtLeast(0)
        if (groups.isNotEmpty()) {
            selectGroup(initial)
            groupBox.getChildAt(initial).post { groupScroll.smoothScrollTo(0, groupBox.getChildAt(initial).top) }
        }
        sheet.setContentView(content)
        sheet.show()
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { container ->
            container.post {
                container.setBackgroundResource(R.drawable.bg_sheet_top)
                container.clipToOutline = true
                container.elevation = 0f
            }
        }
        return sheet
    }
}
