package com.duanju.player

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.duanju.player.cache.CacheStore
import com.duanju.player.cache.CacheState
import com.duanju.player.cache.TransferProgress
import com.duanju.player.core.DirectClient
import com.duanju.player.playback.EpisodeCacheService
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CacheManagerUiTest {
    private fun fixture(id: String = "cache-ui", state: CacheState = CacheState.DOWNLOADING) {
        val store = CacheStore.get(RuntimeEnvironment.getApplication())
        store.accept(DirectClient.SeriesDetail(id, "春风又绿江南岸", "", 3, 0, 1, "", emptyList(), "",
            (1..3).map { DirectClient.SeriesEpisode(it, "v$it", 60, false) }))
        store.file(id, 1).writeBytes(ByteArray(1024))
        store.state(id, 2, state)
        if (state == CacheState.DOWNLOADING) store.progress(id, 2, TransferProgress(state, 2_000_000, 5_000_000, 512_000, 1080))
        store.state(id, 3, state)
    }
    private fun await(check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!check() && System.nanoTime() < deadline) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        shadowOf(Looper.getMainLooper()).idle(); assertTrue(check())
    }
    private fun views(root: View): List<View> = listOf(root) +
        if (root is ViewGroup) (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()
    private fun click(root: View, label: String) = views(root).filterIsInstance<TextView>().first { it.text.toString() == label }.performClick()
    private fun layout(activity: CacheActivity, name: String, width: Int = 360) {
        val root = activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(760, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, 760)
        val bitmap = Bitmap.createBitmap(width, 760, Bitmap.Config.ARGB_8888); root.draw(Canvas(bitmap))
        File("/tmp/hongguo-cache-simple-review").mkdirs()
        File("/tmp/hongguo-cache-simple-review/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun command(activity: CacheActivity, action: String): Intent? {
        var result: Intent? = null
        while (true) {
            val next = shadowOf(activity).nextStartedService ?: break
            if (next.action == action) result = next
        }
        return result
    }
    @Test fun oneCardPerSeriesPausesOnlyThatSeriesWithoutDuplicateTools() {
        fixture()
        fixture("other", CacheState.PAUSED)
        val host = Robolectric.buildActivity(CacheActivity::class.java).setup(); val activity = host.get()
        try {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
            val list = activity.findViewById<RecyclerView>(R.id.cache_list)
            await { list.adapter!!.itemCount == 2 }; layout(activity, "overview-light")
            val texts = views(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse(texts.any { it in listOf("管理", "全部", "缓存任务", "并发设置", "全部暂停", "全部继续", "查看分集", "缓存全集") })
            assertFalse(views(list).any { it is CheckBox })
            assertTrue(list.getChildAt(0).performClick())
            val detail=shadowOf(activity).nextStartedActivity
            assertEquals(DetailActivity::class.java.name,detail.component!!.className)
            assertEquals("cache-ui",detail.getStringExtra("dramaId"))
            assertFalse(detail.hasExtra("startEpisode"))
            click(list.getChildAt(0), "暂停")
            val pause = command(activity, EpisodeCacheService.PAUSE)!!
            assertEquals("cache-ui", pause.getStringExtra("dramaId"))
            assertFalse(pause.hasExtra("numbers"))
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally { host.pause().stop().destroy() }
    }
    @Test fun detailEntryShowsWholeSeriesAndDeleteRequiresConfirmation() {
        fixture(state = CacheState.PAUSED)
        val host = Robolectric.buildActivity(CacheActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), CacheActivity::class.java).putExtra("series", "cache-ui")).setup()
        val activity = host.get()
        try {
            val list = activity.findViewById<RecyclerView>(R.id.cache_list)
            await { list.adapter!!.itemCount == 1 }; layout(activity, "detail-entry")
            click(list.getChildAt(0), "继续")
            val resume = command(activity, EpisodeCacheService.RESUME)!!
            assertEquals("cache-ui", resume.getStringExtra("dramaId")); assertFalse(resume.hasExtra("numbers"))
            list.getChildAt(0).findViewById<View>(R.id.cache_remove).performClick()
            assertNull(shadowOf(activity).nextStartedActivity)
            ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button2).performClick()
            assertNull(command(activity, EpisodeCacheService.DELETE))
            assertTrue(CacheStore.get(activity).file("cache-ui", 1).exists())
            list.getChildAt(0).findViewById<View>(R.id.cache_remove).performClick()
            ShadowDialog.getLatestDialog().findViewById<View>(android.R.id.button1).performClick()
            val deletion = command(activity, EpisodeCacheService.DELETE)!!
            assertEquals("cache-ui", deletion.getStringExtra("dramaId")); assertFalse(deletion.hasExtra("numbers"))
        } finally { host.pause().stop().destroy() }
    }
    @Test @Config(qualifiers = "w320dp-h800dp-night-mdpi")
    fun failedSeriesRetriesAndCompletedCardOpensDetailsWithTimeInDarkLargeFont() {
        fixture("failed", CacheState.FAILED)
        fixture("complete", CacheState.DONE)
        val app = RuntimeEnvironment.getApplication()
        val store = CacheStore.get(app)
        (2..3).forEach { store.file("complete", it).writeText("complete") }
        val cachedAt=System.currentTimeMillis()-TimeUnit.HOURS.toMillis(1)
        (1..3).forEach {assertTrue(store.file("complete",it).setLastModified(cachedAt))}
        HistoryStore.upsert(app, HistoryEntry("complete", "春风又绿江南岸", 3, 2, 12000, 1))
        val host = Robolectric.buildActivity(CacheActivity::class.java).apply {
            val config = android.content.res.Configuration(get().resources.configuration).apply { fontScale = 1.3f }
            get().resources.updateConfiguration(config, get().resources.displayMetrics)
            setup()
        }
        val activity = host.get()
        try {
            val list = activity.findViewById<RecyclerView>(R.id.cache_list)
            await { list.adapter!!.itemCount == 2 }; layout(activity, "overview-dark-large-font", 320)
            click(list.getChildAt(0), "重试")
            val retry = command(activity, EpisodeCacheService.RETRY)!!
            assertEquals("failed", retry.getStringExtra("dramaId")); assertFalse(retry.hasExtra("numbers"))
            val completed=list.getChildAt(1)
            assertEquals(View.GONE,completed.findViewById<View>(R.id.cache_primary).visibility)
            assertEquals(View.GONE,completed.findViewById<View>(R.id.cache_progress).visibility)
            val time=completed.findViewById<TextView>(R.id.cache_status).text.toString()
            assertTrue(time.startsWith("缓存于 "));assertFalse(time.contains("已缓存"))
            assertTrue(time.contains(android.text.format.DateFormat.format("MM-dd HH:mm",cachedAt)))
            assertTrue(completed.performClick())
            val detail = shadowOf(activity).nextStartedActivity
            assertEquals(DetailActivity::class.java.name, detail.component!!.className)
            assertEquals("complete", detail.getStringExtra("dramaId")); assertTrue(detail.getBooleanExtra("fromHistory",false))
            assertFalse(detail.hasExtra("startEpisode"))
            assertEquals(12000L, HistoryStore.find(activity, "complete")!!.positionMs)
            assertFalse(list.getChildAt(0).performLongClick())
            views(list).filter {it.visibility==View.VISIBLE && (it is android.widget.ImageButton || it is com.google.android.material.button.MaterialButton)}.forEach {
                assertTrue(it.width > 0); assertTrue(it.height >= 48)
            }
            assertTrue(completed.height<150)
            assertFalse(views(list).filterIsInstance<TextView>().any {it.text.toString() in listOf("播放","删除")})
        } finally { host.pause().stop().destroy() }
    }
}
