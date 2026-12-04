package com.duanju.player.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VideoCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun file(name: String, size: Int, mtime: Long): File {
        val f = File(temp.root, name)
        f.writeBytes(ByteArray(size))
        f.setLastModified(mtime)
        return f
    }

    @Test
    fun completeLocalCacheNeverNeedsUpstreamResolution() {
        val cached = file("1_1.mp4", 20, 1000)
        val hit = VideoCache.ensureAvailable(cached) { throw IOException("离线，上游不可达") }
        assertTrue(hit)
        assertEquals(20L, cached.length())
    }

    @Test
    fun zeroLengthCacheMustBeDownloadedAndPartialOutputIsRejected() {
        val empty = file("1_1.mp4", 0, 1000)
        assertFalse(VideoCache.ensureAvailable(empty) { empty.writeText("downloaded") })
        assertEquals("downloaded", empty.readText())
        val missing = File(temp.root, "1_2.mp4")
        assertThrows(IOException::class.java) {
            VideoCache.ensureAvailable(missing) { File(temp.root, "1_2.mp4.tmp").writeText("partial") }
        }
        assertFalse(missing.exists())
    }

    @Test
    fun cacheFilesAreNotAutomaticallyEvictedAsUsageGrows() {
        val first = file("1_1.mp4", 400, 1000)
        val second = file("1_2.mp4", 400, 2000)
        val third = file("1_3.mp4", 400, 3000)
        assertEquals(1200L, VideoCache.sizeBytes(temp.root))
        assertTrue(first.exists() && second.exists() && third.exists())
    }

    @Test
    fun onlyExplicitCacheClearRemovesUnprotectedFiles() {
        val dir = VideoCache.dir(RuntimeEnvironment.getApplication())
        val active = File(dir, "1_1.mp4").apply { writeBytes(ByteArray(400)) }
        val saved = File(dir, "1_2.mp4").apply { writeBytes(ByteArray(400)) }
        VideoCache.protect(active).use {
            assertEquals(400L, VideoCache.clear(RuntimeEnvironment.getApplication()))
            assertTrue(active.exists())
            assertFalse(saved.exists())
        }
        active.delete()
    }

    @Test
    fun formatsFileSizes() {
        assertEquals("512 B", VideoCache.formatSize(512))
        assertEquals("8 KB", VideoCache.formatSize(8192))
        assertEquals("7.7 MB", VideoCache.formatSize(8_073_677))
        assertEquals("1.50 GB", VideoCache.formatSize(1_610_612_736))
    }

    @Test
    fun formatsSizes() {
        assertEquals("512 KB", VideoCache.format(512L * 1024))
        assertEquals("2.0 GB", VideoCache.format(2L * 1024 * 1024 * 1024))
        assertEquals("512 MB", VideoCache.format(512L * 1024 * 1024))
    }
}
