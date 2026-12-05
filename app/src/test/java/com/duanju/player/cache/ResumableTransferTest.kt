package com.duanju.player.cache

import com.duanju.player.core.TaskCancellation
import java.net.ServerSocket
import java.net.InetAddress
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class ResumableTransferTest {
    private fun server(test:(String,File,MutableList<Long>,()->Unit)->Unit) {
        val root=kotlin.io.path.createTempDirectory().toFile()
        val ranges=CopyOnWriteArrayList<Long>()
        var version=1
        val server=ServerSocket(0,10,InetAddress.getByName("127.0.0.1"))
        val worker=Thread {
            while(!server.isClosed) try {
                server.accept().use { socket ->
                    socket.soTimeout=2000
                    val reader=socket.getInputStream().bufferedReader()
                    reader.readLine()
                    val headers=generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList()
                    val data=ByteArray(1_800_000) {(it*13+version).toByte()}
                    val range=headers.first {it.startsWith("Range:",true)}.substringAfter("bytes=").split('-')
                    val start=range[0].toInt();val end=minOf(range[1].toInt(),data.lastIndex)
                    ranges.add(start.toLong())
                    socket.getOutputStream().use { output ->
                        output.write(("HTTP/1.1 206 Partial Content\r\nContent-Range: bytes $start-$end/${data.size}\r\n"+
                            "Content-Length: ${end-start+1}\r\nETag: \"v$version\"\r\nConnection: close\r\n\r\n").toByteArray())
                        output.write(data,start,end-start+1)
                    }
                }
            } catch(_:IOException) { }
        }.apply {isDaemon=true;start()}
        try {test("http://127.0.0.1:${server.localPort}/media",root,ranges,{version++})}
        finally {server.close();worker.join(2500);root.deleteRecursively()}
    }
    @Test fun pausePersistsCheckpointAndResumeSkipsSavedBytes()=server {url,root,ranges,_->
        val task=TaskCancellation()
        var spaceChecks=0
        assertThrows(CancellationException::class.java) {
            ResumableTransfer.download(url,"video-1080",root,task,available={if(++spaceChecks==2) task.cancel();100_000_000}) {_,_,_-> }
        }
        val saved=File(root,"source.part").length()
        assertEquals(524288L,saved)
        ranges.clear()
        val output=ResumableTransfer.download(url,"video-1080",root,TaskCancellation(),available={100_000_000}) {_,_,_->}
        assertEquals(1_800_000,output.length().toInt())
        assertEquals(0L,ranges.first())
        assertTrue(ranges.drop(1).all {it>=saved})
        assertArrayEquals(ByteArray(1_800_000) {(it*13+1).toByte()},output.readBytes())
    }
    @Test fun changedResourceDiscardsOldPartialAndDiskFullKeepsCheckpoint()=server {url,root,ranges,change->
        var spaceChecks=0
        assertThrows(CacheSpaceException::class.java) {
            ResumableTransfer.download(url,"video",root,TaskCancellation(),available={if(++spaceChecks==1) 100_000_000 else 0}) {_,_,_->}
        }
        assertTrue(File(root,"checkpoint.json").exists())
        change();ranges.clear()
        val output=ResumableTransfer.download(url,"video",root,TaskCancellation(),available={100_000_000}) {_,_,_->}
        assertArrayEquals(ByteArray(1_800_000) {(it*13+2).toByte()},output.readBytes())
        assertTrue(524288L in ranges)
    }
}
