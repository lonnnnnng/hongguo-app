package com.duanju.player

import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.SearchPage
import com.duanju.player.core.nativeapi.SearchSuggestion
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** long: 搜索联想是可选增强，验证输入触发、点击发起搜索，以及失败时静默隐藏。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w393dp-h780dp-port")
@LooperMode(LooperMode.Mode.PAUSED)
class SearchSuggestionRegressionTest {

    private fun finish(activity: SearchActivity) {
        val executor = SearchActivity::class.java.getDeclaredField("executor")
            .apply { isAccessible = true }.get(activity) as ExecutorService
        executor.submit {}.get(3, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun layout(list: RecyclerView) {
        list.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.AT_MOST))
        list.layout(0, 0, 1080, 1920)
    }

    @Test fun typingShowsSuggestionsAndClickStartsSearch() {
        val host = Robolectric.buildActivity(SearchActivity::class.java)
        val activity = host.get()
        val requested = mutableListOf<String>()
        activity.suggestionsLoader = { keyword, _ ->
            requested += keyword
            listOf(SearchSuggestion("全球死考：刚下刑场你让我去考试一季", "short_play_name"),
                SearchSuggestion("全球食量暴降二十倍我靠干饭封神", "short_play_name"))
        }
        var searched = ""
        activity.searchPage = { keyword, _, _ ->
            searched = keyword
            SearchPage(emptyList(), null)
        }
        try {
            host.setup()
            val input = activity.findViewById<EditText>(R.id.search_input)
            val list = activity.findViewById<RecyclerView>(R.id.search_suggestion_list)
            input.setText("全球")
            idle(300)
            finish(activity)
            assertEquals(listOf("全球"), requested)
            assertEquals(View.VISIBLE, list.visibility)
            assertEquals(2, list.adapter!!.itemCount)
            layout(list)
            val row = requireNotNull(list.findViewHolderForAdapterPosition(0)) { "联想行未布局" }.itemView
            row.performClick()
            finish(activity)
            assertEquals("全球死考：刚下刑场你让我去考试一季", searched)
            assertEquals(View.GONE, list.visibility)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun failureAndEmptyInputHidePanel() {
        val host = Robolectric.buildActivity(SearchActivity::class.java)
        val activity = host.get()
        var failing = false
        activity.suggestionsLoader = { _, _ ->
            if (failing) throw java.io.IOException("offline")
            listOf(SearchSuggestion("归路", "short_play_name"))
        }
        activity.searchPage = { _, _, _ -> SearchPage(emptyList(), null) }
        try {
            host.setup()
            val input = activity.findViewById<EditText>(R.id.search_input)
            val list = activity.findViewById<RecyclerView>(R.id.search_suggestion_list)
            input.setText("归")
            idle(300)
            finish(activity)
            assertEquals(View.VISIBLE, list.visibility)

            failing = true
            input.setText("归路")
            idle(300)
            finish(activity)
            assertEquals(View.GONE, list.visibility)

            input.setText("")
            idle(300)
            finish(activity)
            assertEquals(View.GONE, list.visibility)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun changingKeywordImmediatelyRemovesOldSuggestionRows() {
        val host = Robolectric.buildActivity(SearchActivity::class.java)
        val activity = host.get()
        activity.suggestionsLoader = { _, _ -> listOf(SearchSuggestion("旧候选", "short_play_name")) }
        activity.searchPage = { _, _, _ -> SearchPage(emptyList(), null) }
        try {
            host.setup()
            val input = activity.findViewById<EditText>(R.id.search_input)
            val list = activity.findViewById<RecyclerView>(R.id.search_suggestion_list)
            input.setText("旧")
            idle(300); finish(activity)
            assertEquals(View.VISIBLE, list.visibility)
            input.setText("新")
            assertEquals(View.GONE, list.visibility)
            assertEquals(0, list.adapter!!.itemCount)
        } finally { host.pause().stop().destroy() }
    }
}
