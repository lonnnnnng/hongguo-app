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
}
