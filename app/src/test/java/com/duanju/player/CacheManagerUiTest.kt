package com.duanju.player

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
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
@Config(sdk=[28],qualifiers="w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CacheManagerUiTest {
    private fun fixture() {
        val store=CacheStore.get(RuntimeEnvironment.getApplication())
        store.accept(DirectClient.SeriesDetail("cache-ui","春风又绿江南岸","",3,0,1,"",emptyList(),"",(1..3).map {DirectClient.SeriesEpisode(it,"v$it",60,false)}))
        store.file("cache-ui",1).writeBytes(ByteArray(1024))
        store.state("cache-ui",2,CacheState.DOWNLOADING)
        store.progress("cache-ui",2,TransferProgress(CacheState.DOWNLOADING,2_000_000,5_000_000,512_000,1080))
        store.state("cache-ui",3,CacheState.PAUSED)
    }
    private fun await(check:()->Boolean) {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5)
        while(!check() && System.nanoTime()<deadline) {shadowOf(Looper.getMainLooper()).idle();Thread.sleep(10)}
        shadowOf(Looper.getMainLooper()).idle();assertTrue(check())
    }
    private fun views(root:View):List<View> = listOf(root)+if(root is ViewGroup) (0 until root.childCount).flatMap {views(root.getChildAt(it))} else emptyList()
    private fun click(root:View,label:String) = views(root).filterIsInstance<TextView>().first {it.text.toString()==label}.performClick()
    private fun layout(activity:CacheActivity,name:String) {
        val root=activity.findViewById<View>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(760,View.MeasureSpec.EXACTLY))
        root.layout(0,0,360,760)
        val bitmap=Bitmap.createBitmap(360,760,Bitmap.Config.ARGB_8888);root.draw(Canvas(bitmap))
        File("/tmp/hongguo-cache-review").mkdirs()
        File("/tmp/hongguo-cache-review/$name.png").outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
        bitmap.recycle()
    }
    @Test fun overviewNavigatesToEpisodesAndConcurrencyChoicePersists() {
        fixture()
        val host=Robolectric.buildActivity(CacheActivity::class.java).setup();val activity=host.get()
        try {
            val list=activity.findViewById<RecyclerView>(R.id.cache_list)
            await {list.adapter!!.itemCount==1};layout(activity,"overview-light")
            list.getChildAt(0).performClick()
            val intent=shadowOf(activity).nextStartedActivity
            assertEquals(CacheActivity::class.java.name,intent.component!!.className)
            assertEquals("cache-ui",intent.getStringExtra("series"))
            click(activity.findViewById(android.R.id.content),"并发设置")
            val dialog=ShadowDialog.getLatestDialog()
            dialog.findViewById<LinearLayout>(R.id.app_dialog_choices).getChildAt(2).performClick()
            assertEquals(4,AppSettings.downloadThreads(activity));assertFalse(dialog.isShowing)
        } finally {host.pause().stop().destroy()}
    }
    @Test fun completedEpisodePlaysLocallyAndDeleteRequiresConfirmation() {
        fixture()
        val host=Robolectric.buildActivity(CacheActivity::class.java,Intent(RuntimeEnvironment.getApplication(),CacheActivity::class.java).putExtra("series","cache-ui")).setup()
        val activity=host.get()
        try {
            val list=activity.findViewById<RecyclerView>(R.id.cache_list)
            await {list.adapter!!.itemCount==3};layout(activity,"episodes-light")
            click(list.getChildAt(0),"播放")
            val play=shadowOf(activity).nextStartedActivity
            assertEquals(PlayerActivity::class.java.name,play.component!!.className);assertEquals(1,play.getIntExtra("startEpisode",0))
            click(list.getChildAt(0),"删除")
            var dialog=ShadowDialog.getLatestDialog();dialog.findViewById<View>(android.R.id.button2).performClick()
            assertTrue(CacheStore.get(activity).file("cache-ui",1).exists())
            click(list.getChildAt(0),"删除")
            dialog=ShadowDialog.getLatestDialog();dialog.findViewById<View>(android.R.id.button1).performClick()
            var deletion:Intent?=null
            while(true) {val next=shadowOf(activity).nextStartedService ?: break;if(next.action==EpisodeCacheService.DELETE) deletion=next}
            assertNotNull(deletion);assertEquals("cache-ui",deletion!!.getStringExtra("dramaId"))
            assertArrayEquals(intArrayOf(1),deletion!!.getIntArrayExtra("numbers"))
        } finally {host.pause().stop().destroy()}
    }
    @Test @Config(qualifiers="w360dp-h800dp-night-mdpi")
    fun darkModeBulkSelectionHasVisibleActions() {
        fixture()
        val host=Robolectric.buildActivity(CacheActivity::class.java).setup();val activity=host.get()
        try {
            val list=activity.findViewById<RecyclerView>(R.id.cache_list)
            await {list.adapter!!.itemCount==1}
            click(activity.findViewById(android.R.id.content),"管理")
            click(activity.findViewById(android.R.id.content),"全选")
            layout(activity,"overview-dark-manage")
            assertTrue(views(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>().any {it.text=="完成（1）"})
            click(activity.findViewById(android.R.id.content),"暂停所选")
            var pause:Intent?=null
            while(true) {val next=shadowOf(activity).nextStartedService ?: break;if(next.action==EpisodeCacheService.PAUSE) pause=next}
            assertEquals("cache-ui",pause!!.getStringExtra("dramaId"))
        } finally {host.pause().stop().destroy()}
    }
}
