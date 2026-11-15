package com.duanju.player

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.duanju.player.core.nativeapi.*
import org.junit.Assert.*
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

/** long: 电视端搜索联想的行为回归：输入弹出、遥控器点击词条发起搜索、清空隐藏。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class TvSuggestionRegressionTest {
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    private fun finish(owner: Any) {
        (field(owner, "executor") as ExecutorService).submit {}.get(4, TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun click(activity: TvActivity, text: String) {
        val view = views(activity.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }
        assertTrue(view.isShown)
        view.performClick()
    }
    private fun waitDebounce(owner: Any) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        finish(owner)
    }

    @Test fun typingShowsSuggestionsAndChipStartsSearch() {
        val host = Robolectric.buildActivity(TvActivity::class.java)
        val activity = host.get()
        val queries = ArrayList<String>()
        var searched = ""
        activity.rankingLoader = { _, _, _ -> RankingPage(emptyList(), emptyList(), null) }
        activity.suggestionsLoader = { q, _ ->
            queries += q
            listOf(SearchSuggestion("归路", "short_play_name"), SearchSuggestion("归路电视剧", "common_query"))
        }
        activity.searchLoader = { k, _, _ -> searched = k; SearchPage(emptyList(), null) }
        try {
            host.setup(); finish(activity)
            click(activity, "搜索"); finish(activity)
            val input = views(activity.window.decorView).filterIsInstance<EditText>().first()
            input.setText("归")
            waitDebounce(activity)
            assertEquals(listOf("归"), queries)
            val row = field(activity, "suggestionRow") as View
            assertEquals(View.VISIBLE, row.visibility)
            val chips = views(row).filterIsInstance<TextView>().filter { it.text.isNotEmpty() }
            assertEquals(listOf("归路", "归路电视剧"), chips.map { it.text.toString() })
            assertTrue(chips.first().contentDescription.toString().startsWith("短剧："))

            chips.first().performClick()
            finish(activity)
            assertEquals("归路", searched)
            assertEquals("归路", input.text.toString())
            assertEquals(View.GONE, row.visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun clearingInputHidesSuggestions() {
        val host = Robolectric.buildActivity(TvActivity::class.java)
        val activity = host.get()
        activity.rankingLoader = { _, _, _ -> RankingPage(emptyList(), emptyList(), null) }
        activity.suggestionsLoader = { _, _ -> listOf(SearchSuggestion("归路", "short_play_name")) }
        activity.searchLoader = { _, _, _ -> SearchPage(emptyList(), null) }
        try {
            host.setup(); finish(activity)
            click(activity, "搜索"); finish(activity)
            val input = views(activity.window.decorView).filterIsInstance<EditText>().first()
            val row = field(activity, "suggestionRow") as View
            input.setText("归"); waitDebounce(activity)
            assertEquals(View.VISIBLE, row.visibility)
            input.setText(""); waitDebounce(activity)
            assertEquals(View.GONE, row.visibility)
        } finally { host.pause().stop().destroy() }
    }

    @Test fun changingKeywordRemovesOldChipsBeforeNewRequestRuns() {
        val host = Robolectric.buildActivity(TvActivity::class.java)
        val activity = host.get()
        activity.rankingLoader = { _, _, _ -> RankingPage(emptyList(), emptyList(), null) }
        activity.suggestionsLoader = { _, _ -> listOf(SearchSuggestion("旧候选", "short_play_name")) }
        activity.searchLoader = { _, _, _ -> SearchPage(emptyList(), null) }
        try {
            host.setup(); finish(activity); click(activity, "搜索"); finish(activity)
            val input = views(activity.window.decorView).filterIsInstance<EditText>().first()
            val row = field(activity, "suggestionRow") as View
            input.setText("旧"); waitDebounce(activity)
            assertEquals(View.VISIBLE, row.visibility)
            input.setText("新")
            assertEquals(View.GONE, row.visibility)
            assertFalse(views(row).filterIsInstance<TextView>().any { it.text == "旧候选" })
        } finally { host.pause().stop().destroy() }
    }
}
