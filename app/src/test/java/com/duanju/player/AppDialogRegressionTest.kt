package com.duanju.player

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.core.nativeapi.RankingPage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class AppDialogRegressionTest {
    private fun host() = Robolectric.buildActivity(MainActivity::class.java).apply {
        get().supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentPreAttached(fm: FragmentManager, fragment: Fragment, context: Context) {
                if (fragment is RankingFragment) fragment.pageLoader = { _, _, _, _ -> RankingPage(emptyList(), emptyList(), null) }
            }
        }, false)
        setup()
    }

    @Test fun speedChoicePersistsAndCancelLeavesCurrentSetting() {
        val host = host()
        try {
            val activity = host.get()
            activity.findViewById<View>(R.id.nav_item_settings).performClick()
            activity.supportFragmentManager.executePendingTransactions()
            activity.findViewById<View>(R.id.row_speed).performClick()
            val dialog = ShadowDialog.getLatestDialog()
            screenshot(dialog, "speed-light")
            dialog.findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(2).performClick()
            assertFalse(dialog.isShowing)
            assertEquals(1.5f, AppSettings.speed(activity))
            assertEquals("1.5 倍", activity.findViewById<TextView>(R.id.speed_value).text.toString())
            activity.findViewById<View>(R.id.row_speed).performClick()
            ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button2).performClick()
            assertEquals(1.5f, AppSettings.speed(activity))
            activity.findViewById<View>(R.id.row_theme).performClick()
            val theme = ShadowDialog.getLatestDialog()
            screenshot(theme, "theme-light")
            theme.findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(0).performClick()
            assertFalse(theme.isShowing)
            activity.findViewById<View>(R.id.row_download_threads).performClick()
            val threads = ShadowDialog.getLatestDialog()
            screenshot(threads, "download-threads-light")
            threads.findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(2).performClick()
            assertEquals(4, AppSettings.downloadThreads(activity))
            assertEquals("4 线程", activity.findViewById<TextView>(R.id.download_threads_value).text.toString())
            assertEquals("3 次", activity.findViewById<TextView>(R.id.cache_retries_value).text.toString())
            activity.findViewById<View>(R.id.row_cache_retries).performClick()
            val retries=ShadowDialog.getLatestDialog()
            screenshot(retries,"cache-retries-light")
            retries.findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(0).performClick()
            assertEquals(0,AppSettings.cacheRetryCount(activity))
            assertEquals("关闭",activity.findViewById<TextView>(R.id.cache_retries_value).text.toString())
            activity.findViewById<View>(R.id.row_cache_retries).performClick()
            ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button2).performClick()
            assertEquals(0,AppSettings.cacheRetryCount(activity))
            activity.findViewById<View>(R.id.row_cache_retries).performClick()
            ShadowDialog.getLatestDialog().findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(4).performClick()
            assertEquals(5,AppSettings.cacheRetryCount(activity))
            assertEquals("5 次",activity.findViewById<TextView>(R.id.cache_retries_value).text.toString())
        } finally { ShadowDialog.getLatestDialog()?.dismiss(); host.pause().stop().destroy() }
    }

    @Test fun historyLongPressDeletesOnlyAfterConfirmation() {
        val host = host()
        try {
            val activity = host.get()
            val entry = HistoryEntry("dialog-history", "漫长的季节", 12, 3, 12000, 1)
            HistoryStore.upsert(activity, entry)
            activity.findViewById<View>(R.id.nav_item_history).performClick()
            activity.supportFragmentManager.executePendingTransactions()
            val adapter = activity.findViewById<RecyclerView>(R.id.history_list).adapter as HistoryAdapter
            val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
            adapter.onBindViewHolder(holder, 0)
            holder.itemView.performClick()
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals(DetailActivity::class.java.name, intent.component!!.className)
            assertEquals(entry.id, intent.getStringExtra("dramaId"))
            assertTrue(intent.getBooleanExtra("fromHistory", false))
            holder.itemView.performLongClick()
            var dialog = ShadowDialog.getLatestDialog()
            screenshot(dialog, "history-light")
            dialog.findViewById<View>(android.R.id.button2).performClick()
            assertNotNull(HistoryStore.find(activity, entry.id))
            holder.itemView.performLongClick()
            dialog = ShadowDialog.getLatestDialog()
            dialog.findViewById<View>(android.R.id.button1).performClick()
            assertNull(HistoryStore.find(activity, entry.id))
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.history_empty).visibility)
        } finally { ShadowDialog.getLatestDialog()?.dismiss(); host.pause().stop().destroy() }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w320dp-h800dp-night-mdpi")
    fun darkLargeFontLongUpdateKeepsActionsWithinCard() {
        val host = host()
        try {
            val configuration = Configuration(host.get().resources.configuration).apply {
                uiMode = Configuration.UI_MODE_NIGHT_YES
                fontScale = 1.3f
                screenWidthDp = 320
            }
            assertEquals(Configuration.UI_MODE_NIGHT_YES, host.get().resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            val context = android.view.ContextThemeWrapper(host.get().createConfigurationContext(configuration), R.style.Theme_DuanjuPlayer)
            val dialog = AppDialog.Builder(context).setTitle("发现新版本")
                .setMessage("更新说明\n\n" + "优化界面与后台缓存体验。\n".repeat(40))
                .setIcon(R.drawable.ic_refresh)
                .setPositiveButton("下载 APK", null).setNegativeButton("稍后", null).setNeutralButton("发行说明", null).show()
            screenshot(dialog, "update-dark-large-font")
            val card = dialog.findViewById<View>(R.id.app_dialog_card)!!
            val actions = dialog.findViewById<View>(R.id.app_dialog_actions)!!
            assertTrue(actions.bottom <= card.height)
            assertTrue(dialog.findViewById<View>(R.id.app_dialog_scroll)!!.height > 0)
            dialog.dismiss()
            val history = AppDialog.Builder(context).setTitle("删除播放记录").setIcon(R.drawable.ic_delete)
                .setMessage("确定删除《漫长的季节》的播放记录吗？")
                .setNegativeButton("取消", null).setPositiveButton("删除", null).show()
            screenshot(history, "history-dark")
        } finally { ShadowDialog.getLatestDialog()?.dismiss(); host.pause().stop().destroy() }
    }

    private fun screenshot(dialog: android.app.Dialog, name: String) {
        shadowOf(Looper.getMainLooper()).idle()
        val card = dialog.findViewById<View>(R.id.app_dialog_card)
        val params = dialog.window!!.attributes
        card.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(params.height, View.MeasureSpec.EXACTLY))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bitmap))
        File("/tmp/hongguo-dialog-review").mkdirs()
        File("/tmp/hongguo-dialog-review/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
