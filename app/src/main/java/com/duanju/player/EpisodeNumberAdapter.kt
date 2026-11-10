package com.duanju.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient.SeriesEpisode

/** 选集数字格（6 列）。 */
class EpisodeNumberAdapter(
    private val onPick: (SeriesEpisode) -> Unit
) : RecyclerView.Adapter<EpisodeNumberAdapter.Holder>() {

    private val items = ArrayList<SeriesEpisode>()

    fun submit(list: List<SeriesEpisode>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun indexOf(position: Int): SeriesEpisode? = items.getOrNull(position)

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_episode_number, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val ep = items[position]
        holder.num.text = ep.index.toString()
        val ctx = holder.itemView.context
        // long: 与播放页共用紧凑格子，禁播颜色由 enabled 状态决定，避免复用时残留上一集的底色。
        holder.itemView.isSelected = false
        holder.itemView.alpha = 1f
        holder.itemView.isEnabled = !ep.disabled
        holder.num.setTextColor(resolve(ctx, if (ep.disabled) R.color.app_on_surface_variant else R.color.app_on_bg))
        holder.itemView.contentDescription = "第${ep.index}集" + if (ep.disabled) "，暂不可播放" else "，播放"
        holder.itemView.setOnClickListener { if (!ep.disabled) onPick(ep) }
    }

    private fun resolve(context: android.content.Context, res: Int): Int =
        androidx.core.content.ContextCompat.getColor(context, res)

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val num: TextView = view.findViewById(R.id.num)
    }
}
