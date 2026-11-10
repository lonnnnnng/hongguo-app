package com.duanju.player.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [VideoCacheIdentityTest.HostStat::class])
class VideoCacheIdentityTest {
    @org.robolectric.annotation.Implements(android.system.Os::class)
    class HostStat {
        companion object {
            @JvmStatic @org.robolectric.annotation.Implementation
            fun stat(path: String): android.system.StructStat {
                // long: 默认 shadow 把 inode 置零；静态接口读取宿主真实属性，避免复用其他测试的 Linux shadow 实例。
                val attrs = try { java.nio.file.Files.readAttributes(File(path).toPath(), "unix:dev,ino,size,mode") }
                    catch (error: java.nio.file.NoSuchFileException) {
                        throw android.system.ErrnoException("stat", android.system.OsConstants.ENOENT)
                    }
                return android.system.StructStat((attrs["dev"] as Number).toLong(), (attrs["ino"] as Number).toLong(),
                    (attrs["mode"] as Number).toInt(), 1, 0, 0, 0, (attrs["size"] as Number).toLong(),
                    0, File(path).lastModified() / 1000, 0, 0, 0)
            }
        }
    }
    @get:Rule val temp = TemporaryFolder()

    @Test fun touchingSameCorruptFileDoesNotPreventRecovery() {
        val out = File(temp.root, "1_1.mp4").apply { writeText("bad"); setLastModified(1) }
        val bad = requireNotNull(VideoCache.identity(out))
        VideoCache.touch(out)
        assertTrue(VideoCache.invalidate(out, bad))
        assertFalse(VideoCache.isComplete(out))
        CacheDownload.write(out, TaskCancellation()) { file, _ -> file.writeText("new-cache") }
        assertEquals("new-cache", out.readText())
        assertTrue(temp.root.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun identicalSizeAndTimeReplacementIsNotDeletedByOldPlayer() {
        val out = File(temp.root, "1_1.mp4").apply { writeText("bad"); setLastModified(1000) }
        val bad = requireNotNull(VideoCache.identity(out))
        val replacement = File(temp.root, "replacement.tmp").apply { writeText("new"); setLastModified(1000) }
        assertTrue(replacement.renameTo(out))
        assertFalse(VideoCache.invalidate(out, bad))
        assertEquals("new", out.readText())
    }
}
