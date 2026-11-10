package com.duanju.player

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.DirectClient
import com.duanju.player.core.nativeapi.*
import com.google.android.flexbox.FlexboxLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class MetadataPresentationRegressionTest {
    private val entries = listOf(
        RankingEntry("video:1", "万妖图录传第十四季", null, 1, "10256万热度", "漫剧 · 玄幻 · 姜月初 · 百花宗主",
            "以妖魔之血为墨，以百妖谱为卷，可摹画其形，夺其神通。", "1", 202,
            tags = listOf("173.5万收藏", "440.7万次点赞")),
        RankingEntry("video:2", "装穷提亲，娶到全家嫌弃的她", null, 2, "9625万热度", "AI剧 · 爱情 · 顾承川 · 林小满",
            "顾承川装穷提亲，想要退掉爷爷定下的婚约，却被真心打动。", "2", 80,
            tags = listOf("157.5万收藏", "436.7万次点赞")),
        RankingEntry("video:3", "和离后我带娃踏平魔域第一季", null, 3, "8234万热度", "漫剧 · 玄幻 · 陆清安 · 陆淼淼",
            "陆清安走出旧日情缘，凭借神秘系统与非凡悟性，踏上新的旅程。", "3", 81,
            tags = listOf("1021万收藏", "325.3万次点赞"), label = "新剧"))
    private val detail = DirectClient.SeriesDetail("1", entries[0].title, null, 202, 2980000, 1,
        entries[0].description + "姜月初以百妖谱记录所遇妖魔，于一次次险境中破局成长，守护同伴与家园。",
        listOf("玄幻", "3D", "古装传奇", "奇幻脑洞", "升级流", "大女主", "降妖除魔", "第14季"), "玄幻", listOf(
            DirectClient.SeriesEpisode(1, "one", 120, false), DirectClient.SeriesEpisode(2, "two", 120, false)),
        episodeText = "全202集", hotValue = "10256万热度", score = "8.3",
        stats = listOf("173.5万收藏", "440.7万次点赞"), label = "新剧", roles = "姜月初,百花宗主")

    private fun finish(owner: Any) {
        if (owner is RankingFragment) { finishRanking(owner); return }
        val executor = owner.javaClass.getDeclaredField("executor").apply { isAccessible = true }.get(owner) as ExecutorService
        executor.submit {}.get(3, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun recycledRankingRowClearsStatisticsAndHeatIconForPeople() {
        val host = Robolectric.buildActivity(SearchActivity::class.java).setup()
        try {
            val adapter = RankingAdapter {}
            val holder = adapter.onCreateViewHolder(FrameLayout(host.get()), 0)
            adapter.submit(entries)
            adapter.onBindViewHolder(holder, 2)
            assertEquals(3, holder.stats.childCount)
            assertNotNull(holder.metric.compoundDrawablesRelative[0])
            adapter.submit(listOf(RankingEntry("person:1", "角色名", null, 4, "300万星光", "", "",
                kind = RankingEntry.Kind.PERSON, playable = false)))
            adapter.onBindViewHolder(holder, 0)
            assertEquals(View.GONE, holder.stats.visibility)
            assertEquals(0, holder.stats.childCount)
            assertEquals(View.GONE, holder.subtitle.visibility)
            assertEquals(View.GONE, holder.description.visibility)
            assertTrue(holder.itemView.contentDescription.contains("人物"))
            assertTrue(holder.itemView.contentDescription.contains("暂不可播放"))
            assertNull(holder.metric.compoundDrawablesRelative[0])
        } finally { host.pause().stop().destroy() }
    }

    @Test fun detailsWithMissingOptionalFieldsDoNotClaimScoresLikesOrCompletion() {
        val host = Robolectric.buildActivity(DetailActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java).putExtra("dramaId", "1"))
        host.get().loadDetail = { detail.copy(status = -1, hotValue = "", score = "", subTitles = emptyList(),
            category = "", stats = emptyList(), label = "", roles = "", episodeText = "202集") }
        try {
            host.setup(); finish(host.get())
            for (id in listOf(R.id.detail_heat, R.id.detail_stats, R.id.detail_subtitles, R.id.detail_roles))
                assertEquals(View.GONE, host.get().findViewById<View>(id).visibility)
            val meta = host.get().findViewById<TextView>(R.id.detail_meta).text.toString()
            assertFalse(meta.contains("完结")); assertFalse(meta.contains("连载"))
            host.get().findViewById<View>(R.id.detail_play).performClick()
            assertEquals(1, shadowOf(host.get()).nextStartedActivity.getIntExtra("startEpisode", -1))
        } finally { host.pause().stop().destroy() }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rankingAndDetailLayoutsRenderAtNormalAndAccessibleSizes() {
        try {
            for (night in listOf(false, true)) for (small in listOf(false, true)) {
                val width = if (small) 320 else 430
                RuntimeEnvironment.setQualifiers("w${width}dp-h900dp-port-${if (night) "night" else "notnight"}")
                RuntimeEnvironment.setFontScale(if (small) 1.3f else 1f)
                val suffix = "${if (night) "dark" else "light"}-$width"
                val host = Robolectric.buildActivity(MainActivity::class.java)
                host.get().supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                    override fun onFragmentPreAttached(manager: FragmentManager, fragment: Fragment, context: android.content.Context) {
                        if (fragment is RankingFragment) fragment.pageLoader = { _, _, _, _ -> RankingPage(entries, listOf(
                            RankingCategory("all", "全部", listOf(RankingBoard("ranklist_hot_play_sc", "热播榜")))), null) }
                    }
                }, false)
                try {
                    host.setup()
                    host.get().supportFragmentManager.executePendingTransactions()
                    finish(host.get().supportFragmentManager.findFragmentByTag("ranking")!!)
                    render(host.get().window.decorView, width, "ranking-$suffix")
                    val list = host.get().findViewById<RecyclerView>(R.id.ranking_grid)
                    assertTrue(list.childCount > 0)
                    val card = list.getChildAt(0)
                    val title = card.findViewById<TextView>(R.id.ranking_title)
                    val metric = card.findViewById<TextView>(R.id.ranking_metric)
                    assertTrue(title.width > 0)
                    if (small) assertTrue(metric.top >= title.bottom) else assertTrue(title.right <= metric.left)
                    val badges = card.findViewById<FlexboxLayout>(R.id.ranking_stats)
                    assertEquals(2, badges.childCount)
                    assertLabelsFit(badges)
                } finally { host.pause().stop().destroy() }
                val detailHost = Robolectric.buildActivity(DetailActivity::class.java,
                    Intent(RuntimeEnvironment.getApplication(), DetailActivity::class.java).putExtra("dramaId", "1"))
                detailHost.get().loadDetail = { detail }
                try {
                    detailHost.setup(); finish(detailHost.get())
                    render(detailHost.get().window.decorView, width, "detail-$suffix")
                    val activity = detailHost.get()
                    assertEquals("10256万热度 · 8.3 分", activity.findViewById<TextView>(R.id.detail_heat).text.toString())
                    assertEquals("角色：姜月初 · 百花宗主", activity.findViewById<TextView>(R.id.detail_roles).text.toString())
                    assertLabelsFit(activity.findViewById(R.id.detail_subtitles))
                    assertLabelsFit(activity.findViewById(R.id.detail_stats))
                    assertTrue(activity.findViewById<View>(R.id.detail_play).height >= 48 * activity.resources.displayMetrics.density)
                } finally { detailHost.pause().stop().destroy() }
            }
        } finally { RuntimeEnvironment.setFontScale(1f) }
    }

    private fun assertLabelsFit(box: FlexboxLayout) {
        for (i in 0 until box.childCount) {
            val child = box.getChildAt(i)
            assertTrue(child.right <= box.width)
            assertTrue(child.bottom <= box.height)
            assertFalse(child.isClickable)
        }
    }
    private fun render(view: View, widthDp: Int, name: String) {
        val density = view.resources.displayMetrics.density
        val width = (widthDp * density).toInt()
        val height = (900 * density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, width, height)
        shadowOf(Looper.getMainLooper()).idle()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/reports/metadata-ui/$name.png").apply { parentFile?.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
