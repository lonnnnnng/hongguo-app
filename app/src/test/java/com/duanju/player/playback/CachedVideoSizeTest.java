package com.duanju.player.playback;

import androidx.media3.common.util.UnstableApi;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.ByteBuffer;
import java.util.Arrays;
import kotlin.Pair;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** long: 合成媒体只验证 MP4 元数据读取，不把测试载荷当作真实 BVC2 解码证据。 */
@UnstableApi
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CachedVideoSizeTest {
    @Test public void readsBvc2DimensionsWithoutDecodingSamples() throws Exception {
        Pair<Integer, Integer> size = probeFixture("/media/bvc2-container-fixture.mp4");
        assertEquals(Integer.valueOf(16), size.getFirst());
        assertEquals(Integer.valueOf(16), size.getSecond());
    }

    @Test public void readsHevcDimensionsWhenMovieIndexFollowsMediaData() throws Exception {
        Pair<Integer, Integer> size = probeFixture("/media/hevc-cache-fixture.mp4");
        assertEquals(Integer.valueOf(128), size.getFirst());
        assertEquals(Integer.valueOf(32), size.getSecond());
    }

    @Test public void appliesPixelRatioAndQuarterTurnForLayout() {
        assertEquals(new Pair<>(32, 128), CachedVideoSize.INSTANCE.displaySize(64, 32, 90, 2f));
        assertEquals(new Pair<>(64, 32), CachedVideoSize.INSTANCE.displaySize(64, 32, 0, Float.NaN));
        assertNull(CachedVideoSize.INSTANCE.displaySize(0, 32, 0, 1f));
    }

    @Test public void readsRotationFromTrackMatrix() throws Exception {
        byte[] bytes = fixtureBytes("/media/hevc-cache-fixture.mp4");
        int typeAt = -1;
        for (int i = 4; i + 4 < bytes.length; i++) {
            if (ByteBuffer.wrap(bytes, i, 4).getInt() == 0x746b6864) { typeAt = i; break; }
        }
        assertTrue(typeAt > 0);
        // long: 合成样本的 tkhd v0 矩阵旋转 90 度，保留原 SAR，覆盖容器到布局的完整路径。
        ByteBuffer matrix = ByteBuffer.wrap(bytes);
        matrix.putInt(typeAt + 44, 0).putInt(typeAt + 48, 65536);
        matrix.putInt(typeAt + 56, -65536).putInt(typeAt + 60, 0);
        assertEquals(new Pair<>(32, 128), probeBytes(bytes));
    }

    @Test public void truncatedIndexAndOversizedMetadataFallBack() throws Exception {
        byte[] bytes = fixtureBytes("/media/hevc-cache-fixture.mp4");
        assertNull(probeBytes(Arrays.copyOf(bytes, bytes.length - 8)));
        byte[] oversized = new byte[16];
        ByteBuffer.wrap(oversized).putInt(Integer.MAX_VALUE).putInt(0x6d6f6f76);
        assertNull(probeBytes(oversized));
    }

    @Test public void audioOnlyFileHasNoVideoDimensions() throws Exception {
        assertNull(probeBytes(fixtureBytes("/media/audio-cache-fixture.mp4")));
    }

    @Test public void malformedAndEmptyFilesFallBackWithoutFailingPlayback() throws Exception {
        File empty = File.createTempFile("cached-size-empty", ".mp4");
        File malformed = File.createTempFile("cached-size-bad", ".mp4");
        try {
            Files.write(malformed.toPath(), new byte[] {0, 0, 0, 4, 'f', 't', 'y', 'p'});
            assertNull(CachedVideoSize.INSTANCE.probe(empty));
            assertNull(CachedVideoSize.INSTANCE.probe(malformed));
        } finally {
            Files.deleteIfExists(empty.toPath());
            Files.deleteIfExists(malformed.toPath());
        }
    }

    private static Pair<Integer, Integer> probeFixture(String path) throws Exception {
        Pair<Integer, Integer> result = probeBytes(fixtureBytes(path));
        assertNotNull(result);
        return result;
    }

    private static byte[] fixtureBytes(String path) throws Exception {
        try (InputStream input = CachedVideoSizeTest.class.getResourceAsStream(path)) {
            assertNotNull(input);
            return input.readAllBytes();
        }
    }

    private static Pair<Integer, Integer> probeBytes(byte[] bytes) throws Exception {
        File file = File.createTempFile("cached-size-fixture", ".mp4");
        try {
            Files.write(file.toPath(), bytes);
            return CachedVideoSize.INSTANCE.probe(file);
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }
}
