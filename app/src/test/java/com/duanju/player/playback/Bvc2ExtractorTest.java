package com.duanju.player.playback;

import androidx.media3.common.C;
import androidx.media3.common.DataReader;
import androidx.media3.common.Format;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.*;
import androidx.media3.extractor.text.SubtitleParser;
import com.duanju.player.playback.mp4.Mp4Extractor;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** long: 合成黑色视频只验证容器提取，绝不把伪造的编码标识当作真实解码成功。 */
@UnstableApi
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class Bvc2ExtractorTest {
    @Test public void invalidAtomLengthIsMalformedRatherThanUnsupportedCodec() throws Exception {
        byte[] broken = new byte[] {0, 0, 0, 4, 'f', 't', 'y', 'p'};
        Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
        extractor.init(new Capture());
        androidx.media3.common.ParserException error = assertThrows(androidx.media3.common.ParserException.class,
            () -> extractor.read(input(broken, 0), new PositionHolder()));
        assertTrue(error.contentIsMalformed);
        assertTrue(CachedPlaybackRecovery.INSTANCE.shouldInvalidate(new androidx.media3.common.PlaybackException(
            "cache", error, androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)));
        extractor.release();
    }

    @Test public void metadataModeSkipsMediaPayloadAndStopsBeforeSamples() throws Exception {
        for (String name : new String[] {"bvc2-container-fixture.mp4", "hevc-cache-fixture.mp4"}) {
            byte[] file;
            try (InputStream stream = getClass().getResourceAsStream("/media/" + name)) { file = stream.readAllBytes(); }
            int mdat = 0;
            while (ByteBuffer.wrap(file, mdat + 4, 4).getInt() != 0x6d646174) {
                mdat += ByteBuffer.wrap(file, mdat, 4).getInt();
            }
            final int payloadStart = mdat + 8;
            final int payloadEnd = mdat + ByteBuffer.wrap(file, mdat, 4).getInt();
            Capture output = new Capture();
            Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, Mp4Extractor.FLAG_READ_TRACK_METADATA_ONLY);
            extractor.init(output);
            long position = 0;
            int result, attempts = 0;
            do {
                int[] cursor = {(int) position};
                DefaultExtractorInput input = new DefaultExtractorInput((buffer, offset, length) -> {
                    int count = Math.min(length, file.length - cursor[0]);
                    if (count <= 0) return -1;
                    // long: 真正拦截文件读取，避免“丢弃样本输出”掩盖仍扫描整集视频的退化。
                    assertFalse("Metadata probe read mdat payload", cursor[0] < payloadEnd && cursor[0] + count > payloadStart);
                    System.arraycopy(file, cursor[0], buffer, offset, count);
                    cursor[0] += count;
                    return count;
                }, position, file.length);
                PositionHolder next = new PositionHolder();
                result = extractor.read(input, next);
                position = result == Extractor.RESULT_SEEK ? next.position : input.getPosition();
                assertTrue(++attempts < 100);
            } while (result != Extractor.RESULT_END_OF_INPUT);
            assertNotNull(output.track.format);
            assertTrue(output.track.samples.isEmpty());
            assertEquals(0, output.track.bytes.size());
            extractor.release();
        }
    }

    @Test public void recognizesVideoAndPreservesLengthPrefixedSamplesAcrossSeek() throws Exception {
        byte[] file;
        try (InputStream input = getClass().getResourceAsStream("/media/bvc2-container-fixture.mp4")) { file = input.readAllBytes(); }
        Capture output = new Capture();
        Mp4Extractor extractor = new Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED);
        assertTrue(extractor.sniff(input(file, 0)));
        extractor.init(output);
        readAll(extractor, file, 0);
        assertEquals(Bvc2VideoRenderer.MIME_TYPE, output.track.format.sampleMimeType);
        assertEquals("bvc2", output.track.format.codecs);
        assertEquals(16, output.track.format.width);
        assertEquals(5, output.track.samples.size());
        // long: 视频样本总和必须与 mdat 内容逐字节相同，不能被 MP4 提取器变成 Annex B。
        byte[] joined = output.track.bytes.toByteArray();
        int at = 0;
        while (at < file.length) {
            int size = ByteBuffer.wrap(file, at, 4).getInt();
            if (new String(file, at + 4, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("mdat")) {
                assertArrayEquals(Arrays.copyOfRange(file, at + 8, at + size), joined); break;
            }
            at += size;
        }
        assertTrue(at < file.length);
        assertTrue(output.seekMap.isSeekable());
        SeekPoint point = output.seekMap.getSeekPoints(600000).first;
        assertTrue(point.timeUs <= 600000);
        output.track.samples.clear();
        output.track.flags.clear();
        output.track.bytes.reset();
        extractor.seek(point.position, 600000);
        readAll(extractor, file, point.position);
        assertFalse(output.track.samples.isEmpty());
        assertTrue((output.track.flags.get(0) & C.BUFFER_FLAG_KEY_FRAME) != 0);
        assertEquals(point.timeUs, output.track.samples.get(0).longValue());
        assertArrayEquals(Arrays.copyOfRange(file, (int) point.position, (int) point.position + output.track.bytes.size()), output.track.bytes.toByteArray());
        extractor.release();
    }

    private static DefaultExtractorInput input(byte[] file, long position) {
        ByteArrayInputStream bytes = new ByteArrayInputStream(file, (int) position, file.length - (int) position);
        return new DefaultExtractorInput(bytes::read, position, file.length);
    }

    private static void readAll(Extractor extractor, byte[] file, long position) throws Exception {
        DefaultExtractorInput input = input(file, position);
        PositionHolder next = new PositionHolder();
        int iterations = 0, result;
        while ((result = extractor.read(input, next)) != Extractor.RESULT_END_OF_INPUT) {
            assertTrue(++iterations < 1000);
            if (result == Extractor.RESULT_SEEK) input = input(file, next.position);
        }
    }

    private static final class Capture implements ExtractorOutput {
        final Track track = new Track();
        SeekMap seekMap;
        @Override public TrackOutput track(int id, int type) { assertEquals(C.TRACK_TYPE_VIDEO, type); return track; }
        @Override public void endTracks() {}
        @Override public void seekMap(SeekMap map) { seekMap = map; }
    }

    private static final class Track implements TrackOutput {
        Format format;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final List<Long> samples = new ArrayList<>();
        final List<Integer> flags = new ArrayList<>();
        @Override public void format(Format value) { format = value; }
        @Override public int sampleData(DataReader reader, int length, boolean allow, int part) throws IOException {
            byte[] buffer = new byte[length]; int count = reader.read(buffer, 0, length);
            if (count > 0) bytes.write(buffer, 0, count);
            else if (!allow) throw new EOFException();
            return count;
        }
        @Override public void sampleData(ParsableByteArray data, int length, int part) {
            byte[] buffer = new byte[length]; data.readBytes(buffer, 0, length); bytes.write(buffer, 0, length);
        }
        @Override public void sampleMetadata(long timeUs, int flag, int size, int offset, CryptoData crypto) { samples.add(timeUs); flags.add(flag); }
    }
}
