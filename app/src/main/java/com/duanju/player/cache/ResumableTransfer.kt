package com.duanju.player.cache

import android.util.AtomicFile
import com.duanju.player.core.TaskCancellation
import com.duanju.player.core.nativeapi.nativeAllowedMediaUrl
import com.duanju.player.core.nativeapi.nativeMediaRedirect
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal data class TransferProgress(val state: CacheState, val bytes: Long = 0, val total: Long = 0, val speed: Long = 0, val quality: Int = 0)
internal class CacheSpaceException : IOException("存储空间不足，请清理后继续")

/** long: 原始加密媒体按连续区间落盘；仅已刷盘并登记的区间可续传，明文 MP4 仍由现有原生模块生成。 */
internal object ResumableTransfer {
    private const val BLOCK = 512 * 1024
    private val timer=Executors.newSingleThreadScheduledExecutor { Thread(it,"cache-range-deadline").apply { isDaemon=true } }
    data class Chunk(val bytes: ByteArray, val total: Long, val etag: String)
    fun download(url: String, identity: String, folder: File, task: TaskCancellation,
        available: () -> Long = { folder.usableSpace }, progress: (Long,Long,Long)->Unit): File {
        require(nativeAllowedMediaUrl(url)) { "媒体地址无效" }
        folder.mkdirs()
        val raw=File(folder,"source.part")
        val index=AtomicFile(File(folder,"checkpoint.json"))
        val saved=runCatching { JSONObject(String(index.readFully())) }.getOrNull()
        val first=fetch(url,0,BLOCK-1L,task)
        val fingerprint=hash(identity + "|${first.total}|" + hash(first.bytes))
        // long: 强 ETag 可识别续签地址的同一资源；没有强校验器时只复用完全相同的媒体地址。
        val validator=first.etag.takeIf { it.startsWith('"') } ?: hash(url)
        var position=if(saved?.optString("identity")==fingerprint && saved.optString("validator")==validator)
            saved.optLong("bytes").takeIf { it>=0 && it<=first.total && raw.length()>=it } ?: 0 else 0
        RandomAccessFile(raw,"rw").use { output ->
            output.setLength(position)
            fun checkpoint() {
                output.fd.sync()
                val bytes=JSONObject().put("identity",fingerprint).put("validator",validator).put("bytes",position).put("total",first.total).toString().toByteArray()
                val stream=index.startWrite()
                try { stream.write(bytes); index.finishWrite(stream) } catch(e:Exception) { index.failWrite(stream); throw e }
            }
            var lastBytes=position; var lastTime=System.nanoTime(); var speed=0L
            progress(position,first.total,speed)
            while(position<first.total) {
                task.check()
                if(available() < minOf(BLOCK.toLong(),first.total-position)+2*1024*1024) throw CacheSpaceException()
                val chunk=if(position==0L) first else fetch(url,position,minOf(position+BLOCK-1,first.total-1),task)
                if(chunk.total!=first.total || (first.etag.startsWith('"') && chunk.etag!=first.etag)) throw IOException("媒体资源已变化，请重试")
                task.check()
                output.seek(position); output.write(chunk.bytes); position+=chunk.bytes.size
                checkpoint()
                val now=System.nanoTime(); val elapsed=now-lastTime
                if(elapsed>=TimeUnit.MILLISECONDS.toNanos(500)) {
                    speed=((position-lastBytes)*1_000_000_000.0/elapsed).toLong(); lastBytes=position; lastTime=now
                    progress(position,first.total,speed)
                }
            }
            progress(position,first.total,0)
            task.check()
        }
        return raw
    }
    internal fun fetch(url: String, start: Long, end: Long, task: TaskCancellation): Chunk {
        var current=URI(url)
        repeat(6) { redirects ->
            task.check()
            val c=current.toURL().openConnection() as HttpURLConnection
            c.connectTimeout=10000; c.readTimeout=15000; c.instanceFollowRedirects=false
            c.setRequestProperty("Range","bytes=$start-$end"); c.setRequestProperty("Accept-Encoding","identity")
            c.setRequestProperty("Referer","https://novel.snssdk.com/")
            val deadline=timer.schedule({ c.disconnect() },30,TimeUnit.SECONDS)
            try {
                task.onCancel { c.disconnect() }.use {
                    val code=c.responseCode
                    if(code in listOf(301,302,303,307,308)) {
                        val next=c.getHeaderField("Location")?.let { nativeMediaRedirect(current,it) }
                        if(redirects==5 || next==null) throw IOException("媒体跳转无效")
                        current=next
                    } else {
                        if(code!=206) throw IOException("视频分段请求失败（HTTP $code）")
                        val match=Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(c.getHeaderField("Content-Range").orEmpty()) ?: throw IOException("分段范围无效")
                        val from=match.groupValues[1].toLong(); val to=match.groupValues[2].toLong(); val total=match.groupValues[3].toLong()
                        if(total<=0 || from!=start || to!=minOf(end,total-1) || to<from) throw IOException("分段范围不匹配")
                        val encoding=c.getHeaderField("Content-Encoding")
                        if(encoding!=null && !encoding.equals("identity",true)) throw IOException("分段编码不支持")
                        val length=(to-from+1).toInt()
                        if(c.getHeaderField("Content-Length")?.toLongOrNull()?.let { it!=length.toLong() }==true) throw IOException("分段长度不匹配")
                        val bytes=ByteArray(length)
                        c.inputStream.use { input ->
                            var offset=0
                            while(offset<length) { task.check(); val n=input.read(bytes,offset,length-offset); if(n<0) throw IOException("分段传输中断"); offset+=n }
                            if(input.read()!=-1) throw IOException("分段长度超出范围")
                        }
                        task.check()
                        return Chunk(bytes,total,c.getHeaderField("ETag").orEmpty())
                    }
                }
            } catch(e:Exception) {
                task.check()
                throw IOException(if(e is IOException && (e.message?.startsWith("分段")==true || e.message?.startsWith("视频")==true)) e.message else "下载连接失败，请重试")
            } finally { deadline.cancel(false); c.disconnect() }
        }
        throw IOException("媒体跳转次数过多")
    }
    private fun hash(text:String)=hash(text.toByteArray())
    private fun hash(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
