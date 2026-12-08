package com.duanju.player.cache

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.duanju.player.HistoryStore
import com.duanju.player.core.CacheMeta
import com.duanju.player.core.DirectClient
import com.duanju.player.core.VideoCache
import java.io.File

internal enum class CacheState(val label: String) {
    QUEUED("等待缓存"), PREPARING("准备中"), DOWNLOADING("缓存中"), FINALIZING("整理中"),
    PAUSED("已暂停"), FAILED("失败"), DONE("已缓存"), DELETING("正在删除")
}
internal data class CacheEpisode(
    val series: String, val number: Int, val video: String, val state: CacheState,
    val manual: Boolean, val bytes: Long, val total: Long, val size: Long, val quality: Int,
    val speed: Long, val error: String, val retryCount: Int = 0, val retryAt: Long = 0
) {
    val key get() = "${series}_$number"
    val running get() = state in listOf(CacheState.PREPARING, CacheState.DOWNLOADING, CacheState.FINALIZING)
    val fraction get() = if (state == CacheState.DONE) 1.0 else if (total > 0) (bytes.toDouble() / total).coerceIn(0.0, 0.99) else 0.0
}
internal data class CacheSeries(
    val id: String, val title: String, val cover: String, val count: Int,
    val catalog: String, val error: String, val episodes: List<CacheEpisode>, val lastCachedAt: Long = 0
) {
    val complete get() = episodes.count { it.state == CacheState.DONE }
    val hasTask get() = catalog != "ready" || episodes.any { it.manual && it.state != CacheState.DONE }
    val active get() = catalog in listOf("queued", "loading") || episodes.any { it.running || it.state == CacheState.QUEUED }
    val bytes get() = episodes.sumOf { if (it.state == CacheState.DONE) it.size else it.bytes }
    val speed get() = episodes.sumOf { it.speed }
    val fraction get() = if (episodes.isEmpty()) 0.0 else episodes.sumOf { it.fraction } / episodes.size
    val label get() = when {
        episodes.any { it.state == CacheState.DELETING } -> "正在删除"
        catalog == "loading" -> "读取剧集目录"
        episodes.any { it.running } -> "缓存中"
        episodes.any { it.state == CacheState.QUEUED && it.retryAt > 0 } -> "等待自动重试"
        catalog == "queued" || episodes.any { it.state == CacheState.QUEUED } -> "等待缓存"
        catalog == "paused" || episodes.any { it.state == CacheState.PAUSED } -> "已暂停"
        catalog == "failed" || episodes.any { it.state == CacheState.FAILED } -> "部分失败"
        else -> "已缓存"
    }
}
internal data class CacheSnapshot(val series: List<CacheSeries>, val used: Long, val available: Long)

/** long: 任务状态与剧集信息持久化；磁盘成品为完成状态的最终依据，离线也能管理旧缓存。 */
internal class CacheStore private constructor(context: Context) : SQLiteOpenHelper(context, "cache-manager.db", null, 2) {
    private val app = context.applicationContext
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE series (id TEXT PRIMARY KEY, title TEXT NOT NULL, cover TEXT NOT NULL DEFAULT '', count INTEGER NOT NULL DEFAULT 0, catalog TEXT NOT NULL DEFAULT 'ready', error TEXT NOT NULL DEFAULT '', created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE episode (series TEXT NOT NULL, number INTEGER NOT NULL, video TEXT NOT NULL DEFAULT '', state TEXT NOT NULL, manual INTEGER NOT NULL DEFAULT 0, bytes INTEGER NOT NULL DEFAULT 0, total INTEGER NOT NULL DEFAULT 0, size INTEGER NOT NULL DEFAULT 0, quality INTEGER NOT NULL DEFAULT 0, speed INTEGER NOT NULL DEFAULT 0, error TEXT NOT NULL DEFAULT '', retry_count INTEGER NOT NULL DEFAULT 0, retry_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(series,number))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // long: 原队列和缓存记录原地升级，保留暂停状态及分段进度。
            db.execSQL("ALTER TABLE episode ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE episode ADD COLUMN retry_at INTEGER NOT NULL DEFAULT 0")
        }
    }
    @Synchronized fun remember(id: String, title: String, cover: String = "", count: Int = 0) {
        require(validId(id))
        writableDatabase.execSQL("INSERT OR IGNORE INTO series(id,title,cover,count,created) VALUES(?,?,?,?,?)", arrayOf(id, title.ifBlank { "剧集 $id" }, cover, count, System.currentTimeMillis()))
        if (title.isNotBlank()) writableDatabase.execSQL("UPDATE series SET title=? WHERE id=?", arrayOf(title, id))
        if (cover.isNotBlank()) writableDatabase.execSQL("UPDATE series SET cover=? WHERE id=?", arrayOf(cover, id))
        if (count > 0) writableDatabase.execSQL("UPDATE series SET count=MAX(count,?) WHERE id=?", arrayOf(count, id))
    }
    @Synchronized fun enqueue(id: String, title: String) {
        remember(id, title)
        if (series().first { it.id == id }.active) return
        // long: 重复点击下载全集只补缺集；暂停记录只能由明确的继续/重新缓存操作恢复。
        writableDatabase.execSQL("UPDATE series SET catalog='queued',error='' WHERE id=? AND catalog!='loading'", arrayOf(id))
    }
    @Synchronized fun catalog(id: String, state: String, error: String = "") {
        writableDatabase.execSQL("UPDATE series SET catalog=?,error=? WHERE id=?", arrayOf(state, error, id))
    }
    @Synchronized fun accept(detail: DirectClient.SeriesDetail) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            remember(detail.id, detail.title, detail.cover.orEmpty(), detail.episodes)
            detail.list.filterNot { it.disabled }.distinctBy { it.index }.forEach { ep ->
                db.execSQL("INSERT OR IGNORE INTO episode(series,number,video,state,manual) VALUES(?,?,?,'QUEUED',1)", arrayOf(detail.id, ep.index, ep.vid))
                db.execSQL("UPDATE episode SET video=?,manual=1,retry_count=CASE WHEN state IN ('FAILED','PAUSED') THEN 0 ELSE retry_count END,retry_at=CASE WHEN state IN ('FAILED','PAUSED') THEN 0 ELSE retry_at END,state=CASE WHEN state IN ('DONE','DELETING','PREPARING','DOWNLOADING','FINALIZING') THEN state ELSE 'QUEUED' END,error='' WHERE series=? AND number=?", arrayOf(ep.vid, detail.id, ep.index))
            }
            catalog(detail.id, if (detail.list.any { !it.disabled }) "ready" else "failed", if (detail.list.any { !it.disabled }) "" else "暂无可缓存分集")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    @Synchronized fun episodes(id: String? = null): List<CacheEpisode> = readableDatabase.rawQuery(
        "SELECT * FROM episode" + if (id != null) " WHERE series=? ORDER BY number" else " ORDER BY rowid", id?.let { arrayOf(it) }
    ).use { c -> buildList {
        while(c.moveToNext()) {
            fun s(name: String) = c.getString(c.getColumnIndexOrThrow(name))
            fun n(name: String) = c.getLong(c.getColumnIndexOrThrow(name))
            add(CacheEpisode(s("series"), n("number").toInt(), s("video"), CacheState.valueOf(s("state")), n("manual") != 0L,
                n("bytes"), n("total"), n("size"), n("quality").toInt(), n("speed"), s("error"), n("retry_count").toInt(), n("retry_at")))
        }
    } }
    @Synchronized fun series(): List<CacheSeries> {
        val episodes = episodes().groupBy { it.series }
        return readableDatabase.rawQuery("SELECT * FROM series ORDER BY created", null).use { c -> buildList {
            while(c.moveToNext()) {
                fun s(name: String) = c.getString(c.getColumnIndexOrThrow(name))
                add(CacheSeries(s("id"), s("title"), s("cover"), c.getInt(c.getColumnIndexOrThrow("count")), s("catalog"), s("error"), episodes[s("id")].orEmpty()))
            }
        } }
    }
    @Synchronized fun state(id: String, number: Int, state: CacheState, error: String = "") {
        writableDatabase.execSQL("UPDATE episode SET state=?,error=?,speed=0,retry_at=0,retry_count=CASE WHEN ?='DONE' THEN 0 ELSE retry_count END WHERE series=? AND number=?", arrayOf(state.name, error, state.name, id, number))
    }
    @Synchronized fun fail(id: String, number: Int, retryLimit: Int, now: Long, delayMillis: Long) {
        val ep = episodes(id).firstOrNull { it.number == number } ?: return
        if (!ep.manual || !ep.running) return
        if (ep.retryCount >= retryLimit) {
            state(id, number, CacheState.FAILED, if (ep.retryCount == 0) "下载失败，请重试" else "第 $number 集已重试 ${ep.retryCount} 次，仍失败，可手动重试")
        } else {
            // long: 先持久化次数与到期时间，再让调度器补试；重建服务不能刷新重试预算。
            writableDatabase.execSQL("UPDATE episode SET state='QUEUED',retry_count=?,retry_at=?,speed=0,error=? WHERE series=? AND number=?",
                arrayOf(ep.retryCount + 1, now + delayMillis, "第 $number 集等待自动重试（${ep.retryCount + 1}/$retryLimit）", id, number))
        }
    }
    @Synchronized fun progress(id: String, number: Int, progress: TransferProgress) {
        writableDatabase.execSQL("UPDATE episode SET state=?,bytes=?,total=?,speed=?,quality=? WHERE series=? AND number=? AND state IN ('PREPARING','DOWNLOADING','FINALIZING')",
            arrayOf(progress.state.name, progress.bytes, progress.total, progress.speed, progress.quality, id, number))
    }
    @Synchronized fun pause(id: String? = null, numbers: Set<Int>? = null) = transaction {
        if (numbers == null) {
            if (id == null) writableDatabase.execSQL("UPDATE series SET catalog='paused' WHERE catalog IN ('queued','loading')")
            else writableDatabase.execSQL("UPDATE series SET catalog='paused' WHERE id=? AND catalog IN ('queued','loading')", arrayOf(id))
        }
        selected(id, numbers).filter { it.manual && it.state !in listOf(CacheState.DONE, CacheState.DELETING) }
            .forEach { state(it.series, it.number, CacheState.PAUSED) }
    }
    @Synchronized fun resume(id: String? = null, numbers: Set<Int>? = null, failedOnly: Boolean = false) = transaction {
        if (numbers == null) series().filter { (id == null || it.id == id) && it.catalog in (if (failedOnly) listOf("failed") else listOf("paused","failed")) }
            .forEach { catalog(it.id,"queued") }
        selected(id, numbers).filter { it.manual && it.state in (if(failedOnly) listOf(CacheState.FAILED) else listOf(CacheState.FAILED, CacheState.PAUSED)) }
            .forEach {
                // long: 手动重试已失败分集开启新一轮预算；暂停再继续仍保留已有次数。
                if (it.state == CacheState.FAILED) writableDatabase.execSQL("UPDATE episode SET retry_count=0 WHERE series=? AND number=?", arrayOf(it.series, it.number))
                state(it.series, it.number, CacheState.QUEUED)
            }
    }
    @Synchronized fun selected(id: String?, numbers: Set<Int>?) = episodes(id).filter { numbers == null || it.number in numbers }
    @Synchronized fun markDelete(id: String, numbers: Set<Int>?) = transaction {
        if (numbers == null) catalog(id, "deleting")
        selected(id,numbers).forEach { state(id,it.number,CacheState.DELETING) }
    }
    @Synchronized fun remove(id: String, number: Int) { writableDatabase.delete("episode", "series=? AND number=?", arrayOf(id,number.toString())) }
    @Synchronized fun prune() {
        writableDatabase.execSQL("DELETE FROM series WHERE catalog='deleting' AND NOT EXISTS(SELECT 1 FROM episode WHERE episode.series=series.id)")
    }
    @Synchronized fun recover() {
        writableDatabase.execSQL("UPDATE episode SET speed=0")
        writableDatabase.execSQL("UPDATE episode SET state='QUEUED',speed=0 WHERE state IN ('PREPARING','DOWNLOADING','FINALIZING')")
        writableDatabase.execSQL("UPDATE series SET catalog='queued' WHERE catalog='loading'")
        val legacy = app.getSharedPreferences("episode-cache-queue", Context.MODE_PRIVATE)
        val old = runCatching { org.json.JSONArray(legacy.getString("queue", "[]")) }.getOrDefault(org.json.JSONArray())
        for (i in 0 until old.length()) old.optJSONObject(i)?.let { item ->
            val id=item.optString("id")
            if (validId(id) && series().none { it.id==id && (it.catalog!="ready" || it.episodes.any { episode->episode.manual }) }) enqueue(id,item.optString("title"))
        }
        legacy.edit().remove("queue").apply()
    }
    @Synchronized fun scan(): CacheSnapshot = transaction {
        val history = HistoryStore.list(app).associateBy { it.id.substringAfter(':') }
        val directory = VideoCache.dir(app)
        val completedAt = mutableMapOf<String, Long>()
        val pattern = Regex("^([A-Za-z0-9_-]+)_([0-9]+)\\.mp4$")
        directory.listFiles().orEmpty().forEach { file ->
            val match=pattern.matchEntire(file.name) ?: return@forEach
            if (!VideoCache.isComplete(file)) return@forEach
            val id=match.groupValues[1]; val episode=match.groupValues[2].toIntOrNull() ?: return@forEach
            // long: 完成时间取现有成品中最新的修改时间；扫描、播放和重试不刷新它，旧缓存也可显示原时间。
            completedAt[id] = maxOf(completedAt[id] ?: 0, file.lastModified())
            val h=history[id]
            remember(id,h?.title.orEmpty(),h?.cover.orEmpty(),h?.episodes ?: 0)
            val meta=CacheMeta.get(app,file)
            writableDatabase.execSQL("INSERT OR IGNORE INTO episode(series,number,state) VALUES(?,?,'DONE')",arrayOf(id,episode))
            writableDatabase.execSQL("UPDATE episode SET state='DONE',size=?,bytes=?,total=?,quality=?,speed=0,error='',retry_count=0,retry_at=0 WHERE series=? AND number=? AND state!='DELETING'",arrayOf(file.length(),file.length(),file.length(),meta?.first ?: 0,id,episode))
        }
        episodes().filter { it.state==CacheState.DONE && !VideoCache.isComplete(file(it.series,it.number)) }.forEach {
            if (it.manual) state(it.series,it.number,CacheState.PAUSED,"缓存文件已被清理") else remove(it.series,it.number)
        }
        episodes().filter { it.state != CacheState.DONE && !it.running }.forEach { ep ->
            val folder = com.duanju.player.playback.EpisodeCacheDownloader.partial(app,ep.series,ep.number)
            val saved = runCatching { org.json.JSONObject(String(android.util.AtomicFile(File(folder,"checkpoint.json")).readFully())) }.getOrNull()
            val bytes = minOf(saved?.optLong("bytes") ?: 0, File(folder,"source.part").length())
            writableDatabase.execSQL("UPDATE episode SET bytes=?,total=?,speed=0 WHERE series=? AND number=? AND state NOT IN ('DONE','PREPARING','DOWNLOADING','FINALIZING')",
                arrayOf(bytes,saved?.optLong("total") ?: 0,ep.series,ep.number))
        }
        // long: 旧版中断的转封装残片无法续传；仅清理未被播放器或下载线程占用的临时文件。
        directory.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".tmp") }.forEach { VideoCache.deleteManaged(it) }
        episodes().filter { it.state == CacheState.DONE }.forEach {
            VideoCache.deleteManaged(com.duanju.player.playback.EpisodeCacheDownloader.partial(app,it.series,it.number))
        }
        CacheSnapshot(series().filter { it.episodes.isNotEmpty() || it.catalog != "ready" }
            .map { it.copy(lastCachedAt = completedAt[it.id] ?: 0) },VideoCache.sizeBytes(app),directory.usableSpace)
    }
    private fun <T> transaction(block: () -> T): T {
        val db=writableDatabase
        db.beginTransaction()
        return try { block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
    fun file(id: String, number: Int): File {
        require(validId(id) && number > 0)
        return File(VideoCache.dir(app),"${id}_$number.mp4")
    }
    companion object {
        @Volatile private var instance: CacheStore? = null
        @Synchronized fun get(context: Context): CacheStore {
            val app=context.applicationContext
            val existing=instance
            if(existing != null && existing.app===app) return existing
            return CacheStore(app).also { instance=it }
        }
        fun validId(id: String) = id.matches(Regex("[A-Za-z0-9_-]{1,160}"))
    }
}
