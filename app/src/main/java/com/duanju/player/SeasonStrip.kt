package com.duanju.player

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.SeriesAggregator.Season
import com.duanju.player.core.nativeapi.OnlineDates

/**
 * long: 详情和播放页直接展示系列；每季卡片固定三行（季名、状态、上线时间），
 * 上线时间单独成行，避免“第N季”或日期被单行省略号截断。
 */
class SeasonStrip @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private val heading: TextView
    private val status: TextView
    private val list: RecyclerView
    private var seasons = emptyList<Season>()
    private var currentId = ""
    private var effectiveWidth = 0
    var onPick: (Season) -> Unit = {}

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_season_strip, this, true)
        heading = findViewById(R.id.season_strip_heading)
        status = findViewById(R.id.season_strip_status)
        list = findViewById(R.id.season_strip_list)
        list.layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
        list.adapter = Cards()
        visibility = GONE
    }

    /** long: 按实际可用宽度计算每屏卡片数，避免窄屏只能看到半张卡。 */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && w != effectiveWidth) {
            effectiveWidth = w
            list.adapter?.notifyDataSetChanged()
        }
    }

    fun submit(items: List<Season>, current: String) {
        val reveal = current != currentId || seasons != items
        seasons = items.toList()
        currentId = current
        visibility = if (items.size > 1) VISIBLE else GONE
        heading.text = context.getString(R.string.series_count, items.size)
        status.visibility = GONE
        list.visibility = VISIBLE
        list.adapter?.notifyDataSetChanged()
        val index = items.indexOfFirst { it.id == current }
        if (reveal && index >= 0) list.scrollToPosition(index)
    }

    fun loading() {
        if (status.visibility == VISIBLE) {
            status.text = context.getString(R.string.series_loading)
            status.isClickable = false
            status.isFocusable = false
        }
    }

    fun showError(retry: () -> Unit) {
        visibility = VISIBLE
        heading.text = context.getString(R.string.series_title)
        list.visibility = GONE
        status.visibility = VISIBLE
        status.text = context.getString(R.string.series_retry)
        status.setOnClickListener { retry() }
        status.isFocusable = true
    }

    private fun cardWidth(): Int {
        val screen = effectiveWidth.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val gap = dp(8)
        val count = when {
            seasons.size <= 2 -> seasons.size
            seasons.size == 3 -> 3
            else -> 4
        }.coerceAtLeast(1)
        val available = (screen - dp(28) - gap * (count - 1)) / count
        return available.coerceIn(dp(84), dp(190))
    }

    private inner class Cards : RecyclerView.Adapter<Card>() {
        override fun getItemCount() = seasons.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Card(LayoutInflater.from(parent.context).inflate(R.layout.item_season_card, parent, false), cardWidth())

        override fun onBindViewHolder(holder: Card, position: Int) {
            val season = seasons[position]
            val current = season.id == currentId
            holder.bindWidth(cardWidth())
            holder.itemView.isSelected = current
            holder.title.text = season.title
            holder.title.setTextColor(ContextCompat.getColor(context,
                if (current) R.color.choice_selected_foreground else R.color.app_on_bg))
            holder.badge.visibility = if (current) View.VISIBLE else View.GONE
            holder.meta.text = when {
                season.episodes > 0 -> "全${season.episodes}集"
                !season.playable -> "未上线"
                else -> ""
            }
            holder.meta.setTextColor(ContextCompat.getColor(context,
                if (current) R.color.choice_selected_foreground else R.color.app_on_surface_variant))
            // long: 上线时间来自接口明确的日期字段；拿不到就不猜测，整行隐藏。
            val online = OnlineDates.label(season.onlineDate)
            holder.date.text = online.orEmpty()
            holder.date.visibility = if (online == null) View.GONE else View.VISIBLE
            holder.itemView.contentDescription = listOfNotNull(season.title, holder.meta.text.takeIf { it.isNotBlank() }, online).joinToString("，")
            holder.itemView.setOnClickListener { if (!current) onPick(season) }
        }
    }

    private class Card(view: View, width: Int) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.season_card_title)
        val badge: TextView = view.findViewById(R.id.season_card_badge)
        val meta: TextView = view.findViewById(R.id.season_card_meta)
        val date: TextView = view.findViewById(R.id.season_card_date)
        private var boundWidth = width

        fun bindWidth(value: Int) {
            if (value == boundWidth) return
            boundWidth = value
            val params = itemView.layoutParams ?: return
            params.width = value
            itemView.layoutParams = params
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
