package com.duanju.player.playback

import java.io.Closeable

/** long: 下载调度权属于页面生命周期，不依赖播放源是否已经交付；旧页面不能覆盖新页面的策略。 */
class MediaBackgroundGate(private val apply: (Boolean) -> Unit) {
    private val owners = LinkedHashMap<Long, Boolean>()
    private var nextId = 0L
    private var applied: Boolean? = null

    @Synchronized fun acquire(): Lease {
        val id = ++nextId
        owners[id] = false
        publish()
        return Lease(id)
    }

    private fun publish() {
        val value = owners.values.lastOrNull() ?: true
        if (applied != value) { apply(value); applied = value }
    }

    inner class Lease internal constructor(private val id: Long) : Closeable {
        fun allow(value: Boolean) = synchronized(this@MediaBackgroundGate) {
            if (id in owners) { owners[id] = value; publish() }
        }
        override fun close() = synchronized(this@MediaBackgroundGate) {
            owners.remove(id)
            publish()
        }
    }

    companion object {
        val shared = MediaBackgroundGate { LibrempegSession.allowBackground(it) }
    }
}
