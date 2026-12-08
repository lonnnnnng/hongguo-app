package com.duanju.player

import android.app.Activity
import com.duanju.player.playback.EpisodeCacheService

internal object DownloadSettingsUi {
    fun show(activity:Activity,changed:()->Unit={}) {
        val options=AppSettings.downloadOptions
        AppDialog.Builder(activity).setTitle("最大下载线程数").setIcon(R.drawable.ic_cache_download)
            .setMessage("每个线程同时缓存一集。默认 8 集；降低后多余任务保留进度并排队，加大后立即补充任务。")
            .setSingleChoiceItems(options.map {"$it 线程"+if(it==8) "（默认）" else ""}.toTypedArray(),options.indexOf(AppSettings.downloadThreads(activity))) {_,which->
                AppSettings.setDownloadThreads(activity,options[which])
                if(EpisodeCacheService.running) EpisodeCacheService.command(activity,EpisodeCacheService.LIMIT)
                changed()
            }.setNegativeButton("取消",null).show()
    }

    fun retrySummary(activity: android.content.Context): String =
        AppSettings.cacheRetryCount(activity).let { if (it == 0) "关闭" else "$it 次" }

    fun showRetries(activity:Activity,changed:()->Unit={}) {
        val options=AppSettings.cacheRetryOptions
        AppDialog.Builder(activity).setTitle("失败自动重试次数").setIcon(R.drawable.ic_cache_download)
            .setMessage("每集首次缓存失败后，最多再自动尝试的次数。默认 3 次，0 次为关闭；重试之间会短暂等待，已缓存成功的分集不会重复下载。超过次数后仍可手动重试。")
            .setSingleChoiceItems(options.map { if(it==0) "0 次（关闭）" else "$it 次"+if(it==3) "（默认）" else "" }.toTypedArray(),options.indexOf(AppSettings.cacheRetryCount(activity))) {_,which->
                AppSettings.setCacheRetryCount(activity,options[which])
                if(EpisodeCacheService.running) EpisodeCacheService.command(activity,EpisodeCacheService.RETRY_LIMIT)
                changed()
            }.setNegativeButton("取消",null).show()
    }
}
