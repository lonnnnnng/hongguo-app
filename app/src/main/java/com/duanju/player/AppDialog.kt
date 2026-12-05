package com.duanju.player

import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.AppCompatRadioButton
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.DefaultLifecycleObserver
import com.google.android.flexbox.FlexboxLayout
import com.google.android.material.button.MaterialButton

/** long: 设置、更新与删除共用应用卡片语言；保留系统 Dialog 的返回键、焦点和无障碍语义。 */
internal object AppDialog {
    class Builder(private val context: Context) {
        private var title: CharSequence = ""
        private var message: CharSequence? = null
        private var icon = R.drawable.ic_nav_settings
        private var choices: Array<String>? = null
        private var selected = -1
        private var choiceAction: DialogInterface.OnClickListener? = null
        private var positive: Action? = null
        private var negative: Action? = null
        private var neutral: Action? = null
        private var cancelable = true
        private var progress = false
        private data class Action(val text: String, val listener: DialogInterface.OnClickListener?)

        fun setTitle(value: CharSequence) = apply { title = value }
        fun setMessage(value: CharSequence) = apply { message = value }
        fun setIcon(value: Int) = apply { icon = value }
        fun setCancelable(value: Boolean) = apply { cancelable = value }
        fun setProgress(value: Boolean) = apply { progress = value }
        fun setPositiveButton(text: String, action: DialogInterface.OnClickListener?) = apply { positive = Action(text, action) }
        fun setNegativeButton(text: String, action: DialogInterface.OnClickListener?) = apply { negative = Action(text, action) }
        fun setNeutralButton(text: String, action: DialogInterface.OnClickListener?) = apply { neutral = Action(text, action) }
        fun setSingleChoiceItems(items: Array<String>, checked: Int, action: DialogInterface.OnClickListener) = apply {
            choices = items; selected = checked; choiceAction = action
        }
        fun setItems(items: Array<String>, action: DialogInterface.OnClickListener) = setSingleChoiceItems(items, -1, action)

        fun show(): AppCompatDialog {
            val dialog = AppCompatDialog(context)
            dialog.supportRequestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            val card = LayoutInflater.from(context).inflate(R.layout.dialog_app, null)
            card.findViewById<TextView>(R.id.app_dialog_title).text = title
            card.findViewById<ImageView>(R.id.app_dialog_icon).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(color(R.color.choice_selected_foreground))
            }
            card.findViewById<TextView>(R.id.app_dialog_message).apply {
                text = message
                visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            card.findViewById<View>(R.id.app_dialog_progress).visibility = if (progress) View.VISIBLE else View.GONE
            val optionBox = card.findViewById<LinearLayout>(R.id.app_dialog_choices)
            val selectedColors = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(color(R.color.choice_selected_foreground), color(R.color.app_on_bg)))
            choices?.forEachIndexed { index, label ->
                optionBox.visibility = View.VISIBLE
                val option = AppCompatRadioButton(context).apply {
                    text = label
                    textSize = 15f
                    minHeight = dp(52)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    buttonTintList = selectedColors
                    setTextColor(selectedColors)
                    setBackgroundResource(R.drawable.bg_dialog_option)
                    isChecked = index == selected
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        choiceAction?.onClick(dialog, index)
                    }
                }
                optionBox.addView(option, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(8) })
            }
            val actions = card.findViewById<FlexboxLayout>(R.id.app_dialog_actions)
            fun addAction(action: Action?, which: Int, primary: Boolean = false, fullWidth: Boolean = false) {
                if (action == null) return
                val button = MaterialButton(context).apply {
                    id = when (which) {
                        DialogInterface.BUTTON_POSITIVE -> android.R.id.button1
                        DialogInterface.BUTTON_NEGATIVE -> android.R.id.button2
                        else -> android.R.id.button3
                    }
                    text = action.text
                    textSize = 14f
                    isAllCaps = false
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    minWidth = dp(88)
                    minimumHeight = dp(48)
                    insetTop = 0; insetBottom = 0
                    cornerRadius = dp(12)
                    elevation = 0f
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    backgroundTintList = ColorStateList.valueOf(color(if (primary) R.color.choice_selected_background else R.color.app_surface_variant))
                    setTextColor(color(if (primary) R.color.choice_selected_foreground else R.color.app_on_surface_variant))
                    strokeColor = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                        intArrayOf(color(R.color.accent), color(if (primary) R.color.choice_selected_outline else R.color.app_stroke_soft)))
                    strokeWidth = dp(1)
                    setOnClickListener {
                        dialog.dismiss()
                        action.listener?.onClick(dialog, which)
                    }
                }
                actions.addView(button, FlexboxLayout.LayoutParams(if (fullWidth) -1 else -2, -2).apply {
                    flexGrow = 1f
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
            addAction(neutral, DialogInterface.BUTTON_NEUTRAL, fullWidth = true)
            addAction(negative, DialogInterface.BUTTON_NEGATIVE)
            addAction(positive, DialogInterface.BUTTON_POSITIVE, primary = true)
            if (actions.childCount == 0) actions.visibility = View.GONE
            dialog.setContentView(card)
            dialog.setCancelable(cancelable)
            dialog.setCanceledOnTouchOutside(cancelable)
            dialog.setTitle(title)
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setDimAmount(0.6f)
            }
            val owner = lifecycleOwner(context)
            val lifecycle = object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) { dialog.dismiss() }
            }
            owner?.lifecycle?.addObserver(lifecycle)
            dialog.setOnDismissListener { owner?.lifecycle?.removeObserver(lifecycle) }
            dialog.show()
            // long: 小屏与大字号让正文滚动，底部操作始终可见；宽屏限制卡片宽度，避免铺满电视。
            val metrics = context.resources.displayMetrics
            val width = minOf(dp(400), metrics.widthPixels - dp(40))
            val heightLimit = (metrics.heightPixels * 0.86f).toInt()
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST))
            dialog.window?.setLayout(width, card.measuredHeight)
            if (TvMode.isTelevision(context) || context is TvActivity) {
                (optionBox.getChildAt(selected.coerceAtLeast(0)) ?: dialog.findViewById<View>(android.R.id.button2)
                    ?: dialog.findViewById<View>(android.R.id.button1))?.requestFocus()
            }
            return dialog
        }

        private fun lifecycleOwner(context: Context): LifecycleOwner? = when (context) {
            is LifecycleOwner -> context
            is ContextWrapper -> if (context.baseContext !== context) lifecycleOwner(context.baseContext) else null
            else -> null
        }

        private fun color(id: Int) = ContextCompat.getColor(context, id)
        private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    }
}
