package com.duanju.player

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** long: 前台服务解决生命周期，电池优化豁免解决深度休眠断网；由用户在系统页面明确授权。 */
internal object CacheBackgroundAccess {
    fun unrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun afterStart(activity: Activity) {
        val prefs = activity.getSharedPreferences("cache-background-access", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("notification_asked", false)) {
            prefs.edit().putBoolean("notification_asked", true).apply()
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1201)
        }
        if (!unrestricted(activity)) {
            android.widget.Toast.makeText(activity, "已开始后台缓存。长时间锁屏请在设置 → 后台缓存中允许后台运行", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun show(activity: Activity) {
        val allowed = unrestricted(activity)
        AppDialog.Builder(activity).setTitle("后台缓存")
            .setIcon(R.drawable.ic_cache_download)
            .setMessage(if (allowed) "已允许在后台运行。缓存任务会在离开页面、锁屏后继续，可在通知栏查看进度或停止。\n\n若手机仍暂停缓存，请在系统电池管理中将“短剧”设为不限制，并允许通知。"
                else "缓存任务会在后台继续。为避免未充电、长时间锁屏后被系统暂停，请允许“短剧”不受电池优化限制。\n\n持续下载会增加耗电，完成或停止后会自动释放运行资源。")
            .setNegativeButton("关闭", null)
            .setPositiveButton(if (allowed) "系统应用设置" else "允许后台运行") { _, _ ->
                val intent = if (allowed) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))
                    else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))
                runCatching { activity.startActivity(intent) }.onFailure {
                    runCatching { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                        .onFailure { android.widget.Toast.makeText(activity, "请在系统设置中允许短剧后台运行", android.widget.Toast.LENGTH_LONG).show() }
                }
            }.show()
    }
}
