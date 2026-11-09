package com.duanju.player.core.nativeapi

import java.net.ServerSocket
import java.net.InetAddress
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NativeRemoteVideoTest {
    private val bytes = ByteArray(900_000) { (it % 251).toByte() }

    private fun serve(wrongRange: Boolean = false, block: (String) -> Unit) {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        val reader = socket.getInputStream().bufferedReader()
                        val headers = generateSequence { reader.readLine()?.takeIf(String::isNotEmpty) }.toList()
                        val range = headers.first { it.startsWith("Range:", true) }.substringAfter("bytes=")
                        val parts = range.split('-')
                        val start = parts[0].toInt()
                        val end = minOf(parts[1].toInt(), bytes.lastIndex)
                        val response = "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes ${if (wrongRange) start + 1 else start}-$end/${bytes.size}\r\nContent-Length: ${end - start + 1}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().use { output ->
                            output.write(response.toByteArray(Charsets.US_ASCII))
                            output.write(bytes, start, end - start + 1)
                        }
                    }
                } catch (_: IOException) { /* long: 校验失败时客户端提前断开，继续接受后续测试分段。 */ }
            }
        }.apply { isDaemon = true; start() }
        try { block("http://127.0.0.1:${server.localPort}/video") }
        finally { server.close(); worker.join(2500) }
    }

    @Test fun plainRangesCanSeekAcrossPrefixAndAssembleCompleteFile() = serve { url ->
        NativeRemoteVideo(url, null).use { video ->
            video.prepare()
            assertEquals(bytes.size.toLong(), video.total)
            assertArrayEquals(bytes.copyOfRange(250_000, 300_000), video.read(250_000, 50_000))
            assertArrayEquals(bytes.copyOfRange(20, 53), video.read(20, 33))
            val combined = video.read(0, 512 * 1024) + video.read(512 * 1024L, 512 * 1024)
            assertArrayEquals(bytes, combined)
            assertEquals(0, video.read(bytes.size.toLong(), 10).size)
        }
    }

    @Test fun mismatchedContentRangeIsRejected() = serve(wrongRange = true) { url ->
        NativeRemoteVideo(url, null).use { video -> assertThrows(IOException::class.java) { video.prepare() } }
    }

    @Test fun closedSessionCannotReadOrPrepareAgain() = serve { url ->
        val video = NativeRemoteVideo(url, null).prepare()
        video.close()
        assertThrows(IOException::class.java) { video.read(0, 20) }
        assertThrows(IOException::class.java) { video.prepare() }
    }
}
