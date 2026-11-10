package com.duanju.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.SearchEntry

/** long: 搜索卡片只展示已返回的信息，续页原地追加以保持用户阅读位置。 */
class SearchResultAdapter(private val onClick: (SearchEntry) -> Unit) :
    RecyclerView.Adapter<SearchResultAdapter.Holder>() {

    private val items = ArrayList<SearchEntry>()
    private val ids = HashSet<String>()

    fun submit(list: List<SearchEntry>) {
        items.clear()
        ids.clear()
        list.forEach { if (ids.add(it.drama.id)) items += it }
        notifyDataSetChanged()
    }

    fun append(list: List<SearchEntry>): Int {
        val start = items.size
        list.forEach { if (ids.add(it.drama.id)) items += it }
        val added = items.size - start
        if (added > 0) notifyItemRangeInserted(start, added)
        return added
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_search_result, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = items[position]
        val item = entry.drama
        holder.title.text = item.title
        BitmapLoader.load(item.cover, holder.cover)

        val tag = item.tag
        if (!tag.isNullOrBlank()) {
            holder.tag.visibility = View.VISIBLE
            holder.tag.text = tag
        } else {
            holder.tag.visibility = View.GONE
        }

        val score = item.score
        if (!score.isNullOrBlank() && score != "0") {
            holder.score.visibility = View.VISIBLE
            holder.score.text = "$score 分"
        } else {
            holder.score.visibility = View.GONE
        }

        holder.meta.show(item.category)
        holder.plays.show(listOf(item.hotValue.ifBlank {
            if (item.playCount > 0) HomeAdapter.formatCount(item.playCount) + "播放" else ""
        }, entry.episodeText).filter(String::isNotBlank).joinToString(" · "))
        holder.recommendation.show(entry.recommendation)
        holder.synopsis.show(item.subTitle)
        holder.itemView.isEnabled = entry.playable
        holder.itemView.setOnClickListener(if (entry.playable) View.OnClickListener { onClick(entry) } else null)
    }

    private fun TextView.show(value: String) {
        text = value
        visibility = if (value.isBlank()) View.GONE else View.VISIBLE
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.cover)
        val title: TextView = view.findViewById(R.id.title)
        val tag: TextView = view.findViewById(R.id.tag)
        val score: TextView = view.findViewById(R.id.score)
        val meta: TextView = view.findViewById(R.id.meta)
        val plays: TextView = view.findViewById(R.id.plays)
        val recommendation: TextView = view.findViewById(R.id.search_recommendation)
        val synopsis: TextView = view.findViewById(R.id.search_synopsis)
    }
}
