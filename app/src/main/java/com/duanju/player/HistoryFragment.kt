package com.duanju.player

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class HistoryFragment : Fragment() {

    private lateinit var adapter: HistoryAdapter

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_history, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val empty = view.findViewById<View>(R.id.history_empty)
        val list = view.findViewById<RecyclerView>(R.id.history_list)
        view.findViewById<View>(R.id.history_home).setOnClickListener { (activity as? MainActivity)?.showHome() }
        list.layoutManager = LinearLayoutManager(requireContext())
        adapter = HistoryAdapter(
            onPick = { entry -> openDetail(entry) },
            onDelete = { entry -> confirmDelete(entry) }
        )
        list.adapter = adapter
        refresh(empty)
    }

    override fun onResume() {
        super.onResume()
        view?.let { refresh(it.findViewById(R.id.history_empty)) }
    }

    /** 底部 tab 用 hide/show 切换，不触发 onResume，这里补刷新。 */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) view?.let { refresh(it.findViewById(R.id.history_empty)) }
    }

    private fun refresh(empty: View) {
        val entries = HistoryStore.list(requireContext())
        adapter.submit(entries)
        empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun openDetail(entry: HistoryEntry) {
        startActivity(
            Intent(requireContext(), DetailActivity::class.java)
                .putExtra("dramaId", entry.id)
                .putExtra("fromHistory", true)
                .putExtra("title", entry.title)
                .putExtra("episodes", entry.episodes)
                .putExtra("cover", entry.cover)
        )
    }

    private fun confirmDelete(entry: HistoryEntry) {
        AppDialog.Builder(requireContext())
            .setTitle("删除播放记录")
            .setIcon(R.drawable.ic_delete)
            .setMessage("确定删除《${entry.title}》的播放记录吗？")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                HistoryStore.remove(requireContext(), entry.id)
                view?.let { refresh(it.findViewById(R.id.history_empty)) }
            }
            .show()
    }
}
