package com.duanju.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.LinearLayout
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.google.android.flexbox.FlexboxLayout
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.RankingEntry

/** long: 榜单沿用历史列表的紧凑字号，仍在同一行呈现名次、实体与排行依据。 */
class RankingAdapter(private val onClick: (RankingEntry) -> Unit) : RecyclerView.Adapter<RankingAdapter.Holder>() {
    private var items: List<RankingEntry> = emptyList()
    fun submit(value: List<RankingEntry>) { items = value; notifyDataSetChanged() }
    override fun getItemCount() = items.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_ranking, parent, false))
    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.rank.text = item.rank.toString()
        val context = holder.itemView.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        holder.rank.background = GradientDrawable().apply {
            setColor(ContextCompat.getColor(context, when (item.rank) {
                1 -> R.color.rank_first; 2 -> R.color.rank_second; 3 -> R.color.rank_third; else -> R.color.badge_dark
            }))
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(9).toFloat(), dp(9).toFloat(), 0f, 0f)
        }
        // long: 窄屏或大字体把指标移至标题下方，避免榜单指标挤掉整段剧名。
        val stacked = context.resources.configuration.let { it.screenWidthDp < 360 || it.fontScale > 1.15f } || item.metric.length > 12
        holder.heading.orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        holder.title.layoutParams = LinearLayout.LayoutParams(if (stacked) -1 else 0, -2, if (stacked) 0f else 1f)
        holder.metric.layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginStart = if (stacked) 0 else dp(8)
            topMargin = if (stacked) dp(4) else 0
        }
        holder.title.text = item.title
        holder.metric.text = item.metric
        holder.metric.visibility = if (item.metric.isBlank()) View.GONE else View.VISIBLE
        holder.metric.setCompoundDrawablesRelativeWithIntrinsicBounds(if (item.metric.endsWith("热度")) R.drawable.ic_heat else 0, 0, 0, 0)
        holder.subtitle.text = item.subtitle
        holder.subtitle.visibility = if (item.subtitle.isBlank()) View.GONE else View.VISIBLE
        holder.description.text = item.description
        holder.description.visibility = if (item.description.isBlank()) View.GONE else View.VISIBLE
        InfoBadges.render(holder.stats, item.tags, item.label)
        BitmapLoader.load(item.cover, holder.cover)
        holder.itemView.setOnClickListener { onClick(item) }
        val kindText = when (item.kind) {
            RankingEntry.Kind.PERSON -> "人物资料"
            RankingEntry.Kind.UPCOMING -> "待上线剧集"
            RankingEntry.Kind.SERIES -> "系列剧"
            RankingEntry.Kind.DRAMA -> "短剧"
        }
        holder.itemView.contentDescription = (listOf("第${item.rank}名", kindText, item.label, item.title, item.metric, item.subtitle, item.description) + item.tags +
            if (!item.playable) listOf("暂不可播放") else emptyList())
            .filter(String::isNotBlank).joinToString("，")
    }
    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val rank: TextView = view.findViewById(R.id.ranking_rank)
        val title: TextView = view.findViewById(R.id.ranking_title)
        val cover: ImageView = view.findViewById(R.id.ranking_cover)
        val metric: TextView = view.findViewById(R.id.ranking_metric)
        val subtitle: TextView = view.findViewById(R.id.ranking_subtitle)
        val description: TextView = view.findViewById(R.id.ranking_entry_description)
        val stats: FlexboxLayout = view.findViewById(R.id.ranking_stats)
        val heading: LinearLayout = view.findViewById(R.id.ranking_heading)
    }
}
