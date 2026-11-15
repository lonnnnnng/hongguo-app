package com.duanju.player

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.SearchSuggestion

/** long: 联想列表随输入整体替换；点击词条直接发起搜索。 */
class SearchSuggestionAdapter(private val onClick: (SearchSuggestion) -> Unit) :
    RecyclerView.Adapter<SearchSuggestionAdapter.Holder>() {

    private val items = ArrayList<SearchSuggestion>()

    fun submit(list: List<SearchSuggestion>) {
        items.clear()
        items += list
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_search_suggestion, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        holder.name.text = item.name
        holder.label.text = item.label
        holder.itemView.contentDescription = "${item.label}：${item.name}"
        holder.itemView.setOnClickListener { onClick(item) }
    }

    class Holder(view: android.view.View) : RecyclerView.ViewHolder(view) {
        val name: TextView = view.findViewById(R.id.suggestion_name)
        val label: TextView = view.findViewById(R.id.suggestion_label)
    }
}
