package com.duanju.player

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.cache.*
import com.duanju.player.core.VideoCache
import com.duanju.player.playback.EpisodeCacheService
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.FlexWrap
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors

/** long: 缓存中心只读本地目录与数据库；断网仍能看文件和播放，状态变化不重建整页或抢走遥控器焦点。 */
class CacheFragment:Fragment() {
    private val main=Handler(Looper.getMainLooper())
    private val reader=Executors.newSingleThreadExecutor()
    private var snapshot=CacheSnapshot(emptyList(),0,0)
    private var filter=0
    private var managing=false
    private val selected=LinkedHashSet<String>()
    private var recoveryRequested=false
    private var loading=false
    private var generation=0
    private val seriesId get()=arguments?.getString("series")
    private lateinit var title:TextView
    private lateinit var summary:TextView
    private lateinit var detail:TextView
    private lateinit var manage:MaterialButton
    private lateinit var bulk:FlexboxLayout
    private lateinit var tabs:LinearLayout
    private lateinit var list:RecyclerView
    private lateinit var empty:TextView
    private val adapter=CacheAdapter()
    private val refresh=object:Runnable { override fun run() { load(); if(isResumed && !isHidden) main.postDelayed(this,1000) } }
    override fun onCreateView(inflater:LayoutInflater,container:ViewGroup?,state:Bundle?):View {
        state?.let { filter=it.getInt("filter"); managing=it.getBoolean("managing"); selected.addAll(it.getStringArrayList("selected").orEmpty()) }
        val root=column().apply { setBackgroundColor(color(R.color.app_bg)) }
        if(arguments?.getBoolean("standalone")==true) root.addView(TopBar(requireContext()).apply {
            setTitle(if(seriesId==null) "缓存管理" else "剧集缓存"); setOnBackClickListener { requireActivity().finish() }
        },LinearLayout.LayoutParams(-1,dp(50)))
        val header=row().apply { setPadding(dp(16),dp(10),dp(16),0) }
        title=text(if(seriesId==null) "缓存管理" else "剧集缓存",21,true)
        header.addView(title,LinearLayout.LayoutParams(0,-2,1f))
        manage=button("管理") { managing=!managing; selected.clear(); render() }
        header.addView(manage);root.addView(header)
        val overview=column().apply { setPadding(dp(16),dp(14),dp(16),dp(14)); setBackgroundResource(R.drawable.bg_settings_card) }
        summary=text("正在读取缓存…",17,true); detail=text("",12)
        overview.addView(summary); overview.addView(detail,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
        val tools=FlexboxLayout(requireContext()).apply { flexWrap=FlexWrap.WRAP }
        tools.addView(button("全部暂停") { command(EpisodeCacheService.PAUSE,seriesId) })
        tools.addView(button("全部继续") { command(EpisodeCacheService.RESUME,seriesId) })
        if(seriesId!=null) tools.addView(button("缓存全集") {
            val id=seriesId ?: return@button
            runCatching { EpisodeCacheService.start(requireContext(),id,snapshot.series.firstOrNull {it.id==id}?.title.orEmpty()) }
                .onSuccess { CacheBackgroundAccess.afterStart(requireActivity()) }.onFailure { toast("操作暂未执行，请重试") }
        })
        tools.addView(button("并发设置") { DownloadSettingsUi.show(requireActivity()) { load() } })
        overview.addView(tools,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        root.addView(overview,LinearLayout.LayoutParams(-1,-2).apply { setMargins(dp(16),dp(10),dp(16),dp(8)) })
        tabs=row().apply { setPadding(dp(16),0,dp(16),0) }
        listOf("全部","缓存任务","已缓存").forEachIndexed { index,label ->
            tabs.addView(button(label) { filter=index; selected.clear(); render() },LinearLayout.LayoutParams(0,-2,1f).apply { if(index<2) marginEnd=dp(6) })
        }
        root.addView(tabs)
        bulk=FlexboxLayout(requireContext()).apply { flexWrap=FlexWrap.WRAP; setPadding(dp(16),0,dp(16),0) }
        bulk.addView(button("全选") { selected.clear(); selected.addAll(adapter.rows.map { it.key }); render() })
        bulk.addView(button("暂停所选") { applySelected(EpisodeCacheService.PAUSE) })
        bulk.addView(button("继续所选") { applySelected(EpisodeCacheService.RESUME) })
        bulk.addView(button("删除所选") { confirmDelete(selected.toList()) })
        root.addView(bulk)
        val frame=FrameLayout(requireContext())
        list=RecyclerView(requireContext()).apply {
            id=R.id.cache_list
            layoutManager=LinearLayoutManager(context); adapter=this@CacheFragment.adapter
            clipToPadding=false
            setPadding(dp(16),dp(8),dp(16),dp(if(arguments?.getBoolean("standalone")==true) 20 else 90))
            itemAnimator=null
        }
        empty=text("暂无缓存\n在剧集详情页点击“缓存全集”即可添加",14).apply { gravity=Gravity.CENTER; setPadding(dp(24),dp(24),dp(24),dp(24)) }
        frame.addView(list,FrameLayout.LayoutParams(-1,-1)); frame.addView(empty,FrameLayout.LayoutParams(-1,-1))
        root.addView(frame,LinearLayout.LayoutParams(-1,0,1f))
        return root
    }
    override fun onResume() { super.onResume(); main.removeCallbacks(refresh); main.post(refresh) }
    override fun onPause() { main.removeCallbacks(refresh); super.onPause() }
    override fun onHiddenChanged(hidden:Boolean) { super.onHiddenChanged(hidden); main.removeCallbacks(refresh); if(!hidden && isResumed) main.post(refresh) }
    override fun onSaveInstanceState(out:Bundle) { super.onSaveInstanceState(out); out.putInt("filter",filter);out.putBoolean("managing",managing);out.putStringArrayList("selected",ArrayList(selected)) }
    override fun onDestroyView() { generation++; loading=false; main.removeCallbacksAndMessages(null); super.onDestroyView() }
    override fun onDestroy() { reader.shutdown();super.onDestroy() }
    private fun load() {
        val context=context?.applicationContext ?: return
        if(loading || view==null) return
        loading=true; val owner=generation
        reader.execute {
            val result=runCatching { CacheStore.get(context).scan() }
            main.post {
                loading=false
                if(view==null || generation!=owner) return@post
                result.onSuccess {
                    snapshot=it
                    if(!recoveryRequested && isResumed && !isHidden && it.series.any { series->series.active } && !EpisodeCacheService.running) {
                        recoveryRequested=true
                        runCatching { EpisodeCacheService.command(requireContext(),null) }.onFailure { recoveryRequested=false }
                    }
                    render()
                }.onFailure { empty.text="暂时无法读取缓存，请稍后重试";empty.visibility=View.VISIBLE }
            }
        }
    }
    private data class Row(val key:String,val series:CacheSeries,val episode:CacheEpisode?=null,val selected:Boolean=false,val managing:Boolean=false)
    private fun render() {
        if(view==null) return
        val owner=snapshot.series.firstOrNull { it.id==seriesId }
        title.text=owner?.title ?: if(seriesId==null) "缓存管理" else "剧集缓存"
        summary.text=if(owner==null) "已占用 ${VideoCache.formatSize(snapshot.used)}" else "已缓存 ${owner.complete} / ${maxOf(owner.count,owner.episodes.size)} 集"
        detail.text="可用 ${VideoCache.formatSize(snapshot.available)} · 同时下载 ${AppSettings.downloadThreads(requireContext())} 集"+
            if(snapshot.series.any { it.active }) "\n${snapshot.series.sumOf { s->s.episodes.count { it.running } }} 集下载中 · ${VideoCache.formatSize(snapshot.series.sumOf { it.speed })}/s" else ""
        manage.text=if(managing) "完成（${selected.size}）" else "管理"
        bulk.visibility=if(managing) View.VISIBLE else View.GONE
        for(i in 0 until tabs.childCount) (tabs.getChildAt(i) as MaterialButton).apply {
            isSelected=i==filter
            backgroundTintList=ColorStateList.valueOf(color(if(isSelected) R.color.choice_selected_background else R.color.app_bg))
        }
        val rows=if(seriesId==null) snapshot.series.filter { when(filter) {1->it.hasTask;2->it.complete>0;else->true} }
            .sortedByDescending { it.active }.map { Row(it.id,it,selected=it.id in selected,managing=managing) }
        else owner?.episodes.orEmpty().filter { when(filter) {1->it.manual && it.state!=CacheState.DONE;2->it.state==CacheState.DONE;else->true} }
            .map { Row(it.key,owner!!,it,it.key in selected,managing) }
        adapter.submit(rows)
        empty.text=if(seriesId==null) "暂无缓存\n在剧集详情页点击“缓存全集”即可添加" else "此分类暂无分集"
        empty.visibility=if(rows.isEmpty()) View.VISIBLE else View.GONE
    }
    private fun command(action:String,id:String?=null,numbers:Set<Int>?=null) {
        runCatching { EpisodeCacheService.command(requireContext(),action,id,numbers) }.onFailure { toast("操作暂未执行，请重试") }
        main.postDelayed({load()},250)
    }
    private fun applySelected(action:String) {
        val rows=adapter.rows.filter { it.key in selected }
        if(rows.isEmpty()) {toast("请先选择缓存");return}
        if(seriesId==null) rows.forEach {command(action,it.series.id)} else command(action,seriesId,rows.mapNotNull {it.episode?.number}.toSet())
    }
    private fun confirmDelete(keys:List<String>) {
        val rows=adapter.rows.filter {it.key in keys}
        if(rows.isEmpty()) {toast("请先选择缓存");return}
        val count=rows.sumOf {it.episode?.let {1} ?: it.series.episodes.size}
        val bytes=rows.sumOf {it.episode?.let {e->if(e.state==CacheState.DONE) e.size else e.bytes} ?: it.series.bytes}
        AppDialog.Builder(requireContext()).setTitle("删除缓存").setIcon(R.drawable.ic_delete)
            .setMessage("将删除 $count 集缓存及相关下载任务，约释放 ${VideoCache.formatSize(bytes)}。正在播放的文件会保留。")
            .setNegativeButton("取消",null).setPositiveButton("删除") {_,_->
                if(seriesId==null) rows.forEach {command(EpisodeCacheService.DELETE,it.series.id)}
                else command(EpisodeCacheService.DELETE,seriesId,rows.mapNotNull {it.episode?.number}.toSet())
                selected.clear();render()
            }.show()
    }
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun play(series:CacheSeries,ep:CacheEpisode) {
        startActivity(Intent(requireContext(),PlayerActivity::class.java).putExtra("dramaId",series.id).putExtra("title",series.title)
            .putExtra("cover",series.cover).putExtra("episodes",maxOf(series.count,ep.number)).putExtra("startEpisode",ep.number)
            .putExtra(TvMode.EXTRA,TvMode.enabled(requireActivity(),requireActivity().intent)))
    }
    private inner class CacheAdapter:RecyclerView.Adapter<CacheHolder>() {
        var rows=emptyList<Row>();private set
        fun submit(next:List<Row>) {
            val old=rows
            val diff=DiffUtil.calculateDiff(object:DiffUtil.Callback() {
                override fun getOldListSize()=old.size
                override fun getNewListSize()=next.size
                override fun areItemsTheSame(a:Int,b:Int)=old[a].key==next[b].key
                override fun areContentsTheSame(a:Int,b:Int)=old[a]==next[b]
            })
            rows=next;diff.dispatchUpdatesTo(this)
        }
        override fun getItemCount()=rows.size
        override fun onCreateViewHolder(parent:ViewGroup,type:Int)=CacheHolder()
        override fun onBindViewHolder(holder:CacheHolder,position:Int)=holder.bind(rows[position])
    }
    private inner class CacheHolder:RecyclerView.ViewHolder(column()) {
        private val box=itemView as LinearLayout
        private val name=text("",16,true)
        private val info=text("",12)
        private val status=text("",13)
        private val cover=ImageView(requireContext())
        private val check=CheckBox(requireContext())
        private val progress=ProgressBar(requireContext(),null,android.R.attr.progressBarStyleHorizontal).apply { max=1000;progressTintList=ColorStateList.valueOf(color(R.color.accent)) }
        private val primary=button("") {}
        private val remove=button("删除") {}
        init {
            box.setPadding(dp(14),dp(14),dp(14),dp(10));box.setBackgroundResource(R.drawable.bg_settings_card)
            box.layoutParams=RecyclerView.LayoutParams(-1,-2).apply {bottomMargin=dp(10)}
            val head=row();head.addView(check)
            cover.scaleType=ImageView.ScaleType.CENTER_CROP;cover.setBackgroundResource(R.drawable.bg_cover_rounded);cover.clipToOutline=true
            head.addView(cover,LinearLayout.LayoutParams(dp(48),dp(64)).apply {marginEnd=dp(12)})
            val words=column();words.addView(name);words.addView(info,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(5)})
            head.addView(words,LinearLayout.LayoutParams(0,-2,1f));box.addView(head)
            box.addView(status,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(10)})
            box.addView(progress,LinearLayout.LayoutParams(-1,dp(4)).apply {topMargin=dp(9);bottomMargin=dp(6)})
            val actions=FlexboxLayout(requireContext()).apply {flexWrap=FlexWrap.WRAP}
            actions.addView(primary);actions.addView(remove);box.addView(actions)
            box.isFocusable=true
        }
        fun bind(row:Row) {
            val series=row.series;val ep=row.episode
            check.visibility=if(row.managing) View.VISIBLE else View.GONE
            check.isChecked=row.selected;check.contentDescription="选择${ep?.let {"第 ${it.number} 集"} ?: series.title}"
            check.setOnClickListener { toggle(row.key) }
            cover.visibility=if(ep==null) View.VISIBLE else View.GONE
            if(ep==null) { if(cover.tag!=series.cover) {cover.tag=series.cover;BitmapLoader.load(series.cover,cover)} }
            name.text=ep?.let {"第 ${it.number} 集"} ?: series.title
            info.text=if(ep==null) "已缓存 ${series.complete}/${maxOf(series.count,series.episodes.size)} 集 · ${VideoCache.formatSize(series.bytes)}" else
                listOf(if(ep.manual) "手动缓存" else "播放自动缓存",ep.quality.takeIf {it>0}?.let {"${it}p"},VideoCache.formatSize(if(ep.state==CacheState.DONE) ep.size else ep.bytes)).filterNotNull().joinToString(" · ")
            status.text=if(ep==null) series.label + (if(series.speed>0) " · ${VideoCache.formatSize(series.speed)}/s" else "") + series.error.takeIf {it.isNotBlank()}?.let {"\n$it"}.orEmpty()
                else ep.state.label + when(ep.state) {
                    CacheState.DOWNLOADING -> if(ep.total>0) " · ${(ep.fraction*100).toInt()}% · ${VideoCache.formatSize(ep.bytes)}/${VideoCache.formatSize(ep.total)} · ${VideoCache.formatSize(ep.speed)}/s" else " · ${VideoCache.formatSize(ep.bytes)}"
                    else -> ""
                } + ep.error.takeIf {it.isNotBlank()}?.let {"\n$it"}.orEmpty()
            progress.progress=((ep?.fraction ?: series.fraction)*1000).toInt()
            progress.isIndeterminate=ep?.state==CacheState.PREPARING || ep?.state==CacheState.FINALIZING || (ep==null && series.catalog=="loading")
            primary.visibility=if(row.managing) View.GONE else View.VISIBLE
            remove.visibility=if(row.managing) View.GONE else View.VISIBLE
            primary.text=when {ep?.state==CacheState.DONE->"播放";ep?.running==true || ep?.state==CacheState.QUEUED || (ep==null && series.active)->"暂停";
                ep?.state==CacheState.FAILED || (ep==null && series.label=="部分失败")->"重试失败";ep==null && !series.hasTask->"查看分集";else->"继续"}
            primary.isEnabled=ep?.state!=CacheState.DELETING && series.catalog!="deleting"
            primary.setOnClickListener {when(primary.text.toString()) {
                "播放"->play(series,ep!!)
                "暂停"->command(EpisodeCacheService.PAUSE,series.id,ep?.let {setOf(it.number)})
                "重试失败"->command(EpisodeCacheService.RETRY,series.id,ep?.let {setOf(it.number)})
                "查看分集"->CacheActivity.open(requireContext(),series.id)
                else->command(EpisodeCacheService.RESUME,series.id,ep?.let {setOf(it.number)})
            } }
            remove.setOnClickListener {confirmDelete(listOf(row.key))}
            box.setOnClickListener {if(row.managing) toggle(row.key) else if(ep==null) CacheActivity.open(requireContext(),series.id) else if(ep.state==CacheState.DONE) play(series,ep)}
            box.setOnLongClickListener {managing=true;toggle(row.key);true}
        }
    }
    private fun toggle(key:String) {if(!selected.add(key)) selected.remove(key);render()}
    private fun column()=LinearLayout(requireContext()).apply {orientation=LinearLayout.VERTICAL}
    private fun row()=LinearLayout(requireContext()).apply {orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL}
    private fun text(value:String,size:Int,bold:Boolean=false)=TextView(requireContext()).apply {
        text=value;textSize=size.toFloat();setTextColor(color(if(bold) R.color.app_on_bg else R.color.app_on_surface_variant));if(bold) typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
    }
    private fun button(label:String,action:()->Unit)=MaterialButton(requireContext()).apply {
        layoutParams=ViewGroup.MarginLayoutParams(-2,-2).apply { marginEnd=dp(6) }
        text=label;textSize=12f;isAllCaps=false;minimumHeight=dp(48);minWidth=0;cornerRadius=dp(10)
        insetTop=dp(5);insetBottom=dp(5);setPadding(dp(10),dp(6),dp(10),dp(6));setTextColor(color(R.color.choice_selected_foreground))
        backgroundTintList=ColorStateList.valueOf(color(R.color.choice_selected_background))
        strokeColor=ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused),intArrayOf()),intArrayOf(color(R.color.accent),color(R.color.app_stroke_soft)));strokeWidth=dp(1)
        setOnClickListener {action()}
    }
    private fun color(id:Int)=ContextCompat.getColor(requireContext(),id)
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun toast(message:String)=Toast.makeText(requireContext(),message,Toast.LENGTH_SHORT).show()
}
