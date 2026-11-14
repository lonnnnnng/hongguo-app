package com.duanju.player

import android.content.Context
import android.view.View
import androidx.appcompat.widget.AppCompatImageView

/** long: 电视封面随列宽按2:3预留竖版空间，完整缩放原图，不为凑满两行裁掉上下内容。 */
internal class TvPosterView(context: Context) : AppCompatImageView(context) {
    init {
        scaleType = ScaleType.FIT_CENTER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = View.MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(width * 3 / 2, View.MeasureSpec.EXACTLY))
    }
}
