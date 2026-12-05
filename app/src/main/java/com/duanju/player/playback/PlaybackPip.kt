package com.duanju.player.playback

import android.app.Activity
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.util.Rational
import android.view.View
import androidx.core.content.ContextCompat
import com.duanju.player.AppSettings
import java.io.Closeable

/** long: 系统画中画保留同一个 Activity 和播放器；系统全屏按钮直接恢复原页面，不重新取流或选集。 */
internal class PlaybackPip(
    private val activity: Activity,
    private val video: View,
    private val eligible: () -> Boolean,
    private val playing: () -> Boolean,
    private val aspect: () -> Float,
    private val toggle: () -> Unit,
    private val disabled: () -> Unit
) : Closeable {
    private val prefs=activity.getSharedPreferences("duanju",Context.MODE_PRIVATE)
    private val receiver=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent) {
            if(intent.action==ACTION && active) {toggle();update()}
        }
    }
    private val preferenceListener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
        if(key=="background_pip") {
            if(!AppSettings.backgroundPip(activity) && active) disabled()
            update()
        }
    }
    private var registered=false
    private var entering=false
    val active get()=Build.VERSION.SDK_INT>=26 && activity.isInPictureInPictureMode
    val canEnter get()=supported(activity) && AppSettings.backgroundPip(activity) && systemAllowed(activity) &&
        eligible() && playing() && !activity.isFinishing &&
        !activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked &&
        activity.getSystemService(PowerManager::class.java).isInteractive
    // long: Android 12 自动进入时 onPause 可先于画中画回调；真正不可见的情况统一由 onStop 停止。
    val keepPlayingOnPause get()=active || entering || (Build.VERSION.SDK_INT>=31 && canEnter)

    init {
        if(supported(activity)) {
            ContextCompat.registerReceiver(activity,receiver,IntentFilter(ACTION),ContextCompat.RECEIVER_NOT_EXPORTED)
            prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
            registered=true
        }
    }
    fun update() {
        if(Build.VERSION.SDK_INT<26 || !supported(activity) || activity.isDestroyed) return
        runCatching { activity.setPictureInPictureParams(params()) }
    }
    fun leave() {
        if(Build.VERSION.SDK_INT<26 || !canEnter) return
        update()
        if(Build.VERSION.SDK_INT<31) {
            entering=runCatching { activity.enterPictureInPictureMode(params()) }.getOrDefault(false)
        }
    }
    fun modeChanged() {entering=false}
    fun stopped() {entering=false}
    @androidx.annotation.RequiresApi(26)
    private fun params():PictureInPictureParams {
        val heightOverWidth=aspect().takeIf {it.isFinite() && it>0f} ?: (16f/9f)
        // long: 留出浮点舍入余量，极端宽高比也不能越过系统 1/2.39 至 2.39 的合法边界。
        val widthOverHeight=(1f/heightOverWidth).coerceIn(0.42f,2.38f)
        val builder=PictureInPictureParams.Builder().setAspectRatio(Rational((widthOverHeight*10000).toInt(),10000))
        val source=Rect()
        if(video.getGlobalVisibleRect(source) && !source.isEmpty) builder.setSourceRectHint(source)
        val control=PendingIntent.getBroadcast(activity,2101,Intent(ACTION).setPackage(activity.packageName),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val label=if(playing()) "暂停" else "播放"
        builder.setActions(listOf(RemoteAction(Icon.createWithResource(activity,if(playing()) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),label,label,control)))
        if(Build.VERSION.SDK_INT>=31) builder.setAutoEnterEnabled(canEnter).setSeamlessResizeEnabled(true)
        return builder.build()
    }
    override fun close() {
        if(registered) {
            prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            activity.unregisterReceiver(receiver)
            registered=false
        }
    }
    companion object {
        internal const val ACTION="com.duanju.player.PIP_PLAY_PAUSE"
        fun supported(context:Context)=Build.VERSION.SDK_INT>=26 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        fun systemAllowed(context:Context):Boolean = Build.VERSION.SDK_INT>=26 && runCatching {
            context.getSystemService(AppOpsManager::class.java).checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE,Process.myUid(),context.packageName) in
                listOf(AppOpsManager.MODE_ALLOWED,AppOpsManager.MODE_DEFAULT)
        }.getOrDefault(false)
    }
}
