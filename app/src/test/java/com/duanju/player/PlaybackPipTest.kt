package com.duanju.player

import android.app.Activity
import android.app.AppOpsManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.duanju.player.playback.MediaBackgroundGate
import com.duanju.player.playback.PlaybackPip
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowActivity
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/** long: 测试模拟系统画中画状态切换，播放器、生命周期、设置与布局使用真实实现。 */
@Implements(Activity::class)
class PipActivityShadow:ShadowActivity() {
    var pip=false
    var params:PictureInPictureParams?=null
    var entries=0
    @Implementation override fun isInPictureInPictureMode()=pip
    @Implementation override fun enterPictureInPictureMode(params:PictureInPictureParams):Boolean {
        this.params=params;pip=true;entries++;return true
    }
    @Implementation fun setPictureInPictureParams(params:PictureInPictureParams) {this.params=params}
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28,34],shadows=[PipActivityShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class PlaybackPipTest {
    private fun host()=Robolectric.buildActivity(PlayerActivity::class.java,
        Intent(RuntimeEnvironment.getApplication(),PlayerActivity::class.java).putExtra("dramaId","pip-test").putExtra("episodes",2)).apply {
        val activity=get()
        shadowOf(RuntimeEnvironment.getApplication() as android.app.Application).grantPermissions("com.duanju.player.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE,true)
        shadowOf(activity.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        activity.mediaBackgroundGate=MediaBackgroundGate {}
        activity.loadSeries={_,_->throw IOException("offline fixture")}
        activity.loadSeasons={_,_,_->emptyList()};activity.loadSeasonDates={_,_,_->}
        activity.prepareEpisode={_,_,_,_->}
        setup()
        (field(activity,"executor") as ExecutorService).submit {}.get(4,TimeUnit.SECONDS)
        shadowOf(Looper.getMainLooper()).idle()
        val player=engine(activity)
        player.setMediaItem(MediaItem.fromUri("file:///fixture.mp4"),12000)
        setField(activity,"stageReady",true)
        val playback=field(activity,"playback") as PlaybackState
        playback.ready(playback.selectedEpisode,playback.generation)
        player.setPlaybackSpeed(1.5f);player.play()
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun field(activity:PlayerActivity,name:String)=PlayerActivity::class.java.getDeclaredField(name).apply {isAccessible=true}.get(activity)
    private fun setField(activity:PlayerActivity,name:String,value:Any)=PlayerActivity::class.java.getDeclaredField(name).apply {isAccessible=true}.set(activity,value)
    private fun engine(activity:PlayerActivity)=field(activity,"player") as ExoPlayer
    private fun leave(activity:PlayerActivity)=PlayerActivity::class.java.getDeclaredMethod("onUserLeaveHint").apply {isAccessible=true}.invoke(activity)
    private fun enter(activity:PlayerActivity):PipActivityShadow {
        val shadow=Shadow.extract<PipActivityShadow>(activity)
        leave(activity)
        if(Build.VERSION.SDK_INT>=31) {assertTrue(shadow.params!!.isAutoEnterEnabled);shadow.pip=true} else assertEquals(1,shadow.entries)
        activity.onPictureInPictureModeChanged(true,activity.resources.configuration)
        return shadow
    }
    @Test fun landscapeVideoUsesLandscapeFullscreenButPortraitPipRoundTrip() {
        val host = host()
        val activity = host.get()
        try {
            setField(activity, "videoWidth", 1920)
            setField(activity, "videoHeight", 1080)
            setField(activity, "videoPixelRatio", 1f)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
            activity.findViewById<View>(R.id.custom_fullscreen).performClick()
            assertEquals(View.GONE, activity.findViewById<View>(R.id.episode_panel).visibility)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
            val shadow = enter(activity)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
            host.pause()
            shadow.pip = false
            activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
            host.resume()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.episode_panel).visibility)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        } finally {
            host.pause().stop().destroy()
        }
    }
    @Test fun portraitVideoStaysPortraitInFullscreen() {
        val host = host()
        val activity = host.get()
        try {
            setField(activity, "videoWidth", 1080)
            setField(activity, "videoHeight", 1920)
            setField(activity, "videoPixelRatio", 1f)
            activity.findViewById<View>(R.id.custom_fullscreen).performClick()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, activity.requestedOrientation)
        } finally {
            host.pause().stop().destroy()
        }
    }
    @Test fun leaveKeepsPlaybackAndExpandRestoresSameSessionAndPosition() {
        val host=host();val activity=host.get();val player=engine(activity)
        try {
            val shadow=enter(activity)
            host.pause()
            assertTrue(player.playWhenReady)
            assertEquals(View.GONE,activity.findViewById<View>(R.id.episode_panel).visibility)
            assertEquals(View.GONE,activity.findViewById<View>(R.id.player_top_bar).visibility)
            assertFalse(activity.findViewById<PlayerView>(R.id.player_view).useController)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT,activity.findViewById<View>(R.id.video_container).layoutParams.height)
            shadow.params!!.actions.single().actionIntent.send()
            shadowOf(Looper.getMainLooper()).idle();assertFalse(player.playWhenReady)
            shadow.params!!.actions.single().actionIntent.send()
            shadowOf(Looper.getMainLooper()).idle();assertTrue(player.playWhenReady)
            shadow.pip=false;activity.onPictureInPictureModeChanged(false,activity.resources.configuration)
            host.resume()
            assertSame(player,engine(activity));assertEquals(12000L,player.currentPosition)
            assertEquals(1.5f,player.playbackParameters.speed)
            assertTrue(player.playWhenReady);assertTrue(activity.findViewById<PlayerView>(R.id.player_view).useController)
            assertEquals(View.VISIBLE,activity.findViewById<View>(R.id.episode_panel).visibility)
            assertEquals(View.VISIBLE,activity.findViewById<View>(R.id.player_top_bar).visibility)
            assertEquals(12000L,HistoryStore.find(activity,"pip-test")!!.positionMs)
        } finally {host.pause().stop().destroy()}
    }
    @Test fun closingWindowStopsSoundAndDisablingSettingPreventsAutomaticEntry() {
        val host=host();val activity=host.get();val player=engine(activity)
        try {
            val shadow=enter(activity);host.pause().stop()
            assertFalse(player.playWhenReady)
            shadow.pip=false;activity.onPictureInPictureModeChanged(false,activity.resources.configuration)
            host.start().resume()
            AppSettings.setBackgroundPip(activity,false);player.play();shadowOf(Looper.getMainLooper()).idle()
            val entries=shadow.entries;leave(activity)
            assertEquals(entries,shadow.entries)
            if(Build.VERSION.SDK_INT>=31) assertFalse(shadow.params!!.isAutoEnterEnabled)
            host.pause();assertFalse(player.playWhenReady)
            host.resume()
        } finally {host.pause().stop().destroy()}
    }
    @Test fun disablingWhileFloatingClosesWindowAndSystemDenialNeverLeavesBackgroundAudio() {
        val host=host();val activity=host.get();val player=engine(activity)
        try {
            enter(activity);host.pause()
            AppSettings.setBackgroundPip(activity,false);shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing);assertFalse(player.playWhenReady)
        } finally {host.stop().destroy()}
        val next=host();val blocked=next.get()
        try {
            AppSettings.setBackgroundPip(blocked,true)
            shadowOf(blocked.getSystemService(AppOpsManager::class.java)).setMode(AppOpsManager.OPSTR_PICTURE_IN_PICTURE,Process.myUid(),blocked.packageName,AppOpsManager.MODE_IGNORED)
            leave(blocked)
            assertEquals(0,Shadow.extract<PipActivityShadow>(blocked).entries)
            next.pause();assertFalse(engine(blocked).playWhenReady);next.resume()
        } finally {next.pause().stop().destroy()}
    }
    @Test fun pausedPlaybackDoesNotCreateWindow() {
        val host=host();val activity=host.get()
        try {
            engine(activity).pause();shadowOf(Looper.getMainLooper()).idle();leave(activity)
            val shadow=Shadow.extract<PipActivityShadow>(activity)
            assertEquals(0,shadow.entries)
            if(Build.VERSION.SDK_INT>=31) assertFalse(shadow.params!!.isAutoEnterEnabled)
        } finally {host.pause().stop().destroy()}
    }
    @Test fun unsupportedDeviceKeepsNormalPauseBehavior() {
        val host=host();val activity=host.get()
        try {
            shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE,false)
            assertFalse(PlaybackPip.supported(activity));leave(activity)
            host.pause();assertFalse(engine(activity).playWhenReady);host.resume()
        } finally {host.pause().stop().destroy()}
    }
}
