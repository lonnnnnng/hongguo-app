package com.duanju.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

/** 选集数字格：只渲染当前分组，选中集高亮。 */
class EpisodeAdapter(
    private val onPick: (Int) -> Unit
) : RecyclerView.Adapter<EpisodeAdapter.Holder>() {

    private var numbers: List<Int> = emptyList()
    private var current = 1

    fun submit(list: List<Int>, selected: Int) {
        numbers = list
        current = selected
        notifyDataSetChanged()
    }

    fun setSelected(episode: Int) {
        if (current == episode) return
        current = episode
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(
            if (TvMode.isTelevisionView(parent)) R.layout.item_tv_episode else R.layout.item_episode_number, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val episode = numbers[position]
        val selected = episode == current
        holder.number.text = episode.toString()
        // long: 统一由背景 selector 呈现36dp格子，当前集仅切状态，不能覆盖 XML 的内缩背景。
        holder.itemView.isSelected = selected
        holder.itemView.contentDescription = "第${episode}集" + if (selected) "，当前集" else "，播放"
        holder.number.setTextColor(
            ContextCompat.getColor(holder.itemView.context,
                if (selected) R.color.choice_selected_foreground else R.color.app_on_bg)
        )
        holder.itemView.setOnClickListener { onPick(episode) }
        TvMode.styleFocusable(holder.itemView)
    }

    override fun getItemCount(): Int = numbers.size

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val number: TextView = view.findViewById(R.id.num)
    }
}
