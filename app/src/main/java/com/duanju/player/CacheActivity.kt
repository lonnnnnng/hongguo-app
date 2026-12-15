package com.duanju.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

class CacheActivity:AppCompatActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        val television = TvMode.enabled(this, intent)
        if (television) delegate.localNightMode = androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        requestedOrientation = TvMode.screenOrientation(television)
        setContentView(FrameLayout(this).apply { id=R.id.cache_container; fitsSystemWindows=true })
        if(savedInstanceState==null) supportFragmentManager.beginTransaction().replace(R.id.cache_container,CacheFragment().apply {
            arguments=Bundle().apply { putString("series",intent.getStringExtra("series")); putBoolean("standalone",true) }
        }).commit()
    }
    companion object {
        fun open(context:Context,id:String?=null)=context.startActivity(Intent(context,CacheActivity::class.java).putExtra("series",id)
            .putExtra(TvMode.EXTRA,context is TvActivity || TvMode.isTelevision(context)))
    }
}
