package com.duanju.player.playback;

import androidx.media3.common.C;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@androidx.media3.common.util.UnstableApi
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class Bvc2DecoderTest {
    @Test public void displayTransformKeepsRawPlanesAndAppliesRotationAndPixelRatio() {
        Bvc2OutputBuffer output = new Bvc2OutputBuffer(buffer -> {});
        output.frameWidth = 720; output.frameHeight = 576;
        output.configureDisplay(new androidx.media3.common.Format.Builder().setRotationDegrees(90).setPixelWidthHeightRatio(16f / 15).build());
        assertEquals(576, output.width);
        assertEquals(768, output.height);
        assertEquals(720, output.frameWidth);
        assertEquals(576, output.frameHeight);
        output.configureDisplay(new androidx.media3.common.Format.Builder().setRotationDegrees(0).setPixelWidthHeightRatio(1).build());
        assertEquals(720, output.width);
        assertEquals(576, output.height);
    }

    @Test public void delayedReorderedFramesAreDrainedBeforeEndOfStream() throws Exception {
        FakeBackend backend = new FakeBackend();
        Bvc2Decoder decoder = new Bvc2Decoder(backend);
        try {
            queue(decoder, 0, false); queue(decoder, 2000, false); queue(decoder, 1000, false);
            queue(decoder, 0, true);
            List<Long> times = drain(decoder);
            assertEquals(Arrays.asList(0L, 1000L, 2000L), times);
            assertEquals(1, backend.endCalls);
        } finally { decoder.release(); }
        assertTrue(backend.closed);
    }

    @Test public void unacceptedPacketIsRetriedAndOutputUsesFrameTimestamp() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.rejectFirst = true;
        Bvc2Decoder decoder = new Bvc2Decoder(backend);
        try {
            queue(decoder, 2000, false); queue(decoder, 0, true);
            assertEquals(Arrays.asList(1000L, 2000L), drain(decoder));
            assertEquals(Arrays.asList(2000L, 2000L), backend.submitted);
        } finally { decoder.release(); }
    }

    @Test public void flushDiscardsInFlightOldFrameAndPreservesNewSeekCutoff() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.entered = new CountDownLatch(1);
        backend.resume = new CountDownLatch(1);
        backend.emitImmediately = true;
        Bvc2Decoder decoder = new Bvc2Decoder(backend);
        try {
            queue(decoder, 1000, false);
            assertTrue(backend.entered.await(2, TimeUnit.SECONDS));
            decoder.flush();
            decoder.setOutputStartTimeUs(4000);
            backend.resume.countDown();
            queue(decoder, 3000, false); queue(decoder, 4000, false); queue(decoder, 0, true);
            assertEquals(Arrays.asList(4000L), drain(decoder));
            assertEquals(1, backend.flushCalls);
        } finally { backend.resume.countDown(); decoder.release(); }
    }

    @Test public void releaseWhileOutputQueueFullStopsWorker() throws Exception {
        FakeBackend backend = new FakeBackend(); backend.emitImmediately = true;
        Bvc2Decoder decoder = new Bvc2Decoder(backend);
        for (int i = 0; i < 8; i++) queue(decoder, i * 1000, false);
        decoder.release();
        assertTrue(backend.closed);
    }

    private static void queue(Bvc2Decoder decoder, long pts, boolean end) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        DecoderInputBuffer input;
        while ((input = decoder.dequeueInputBuffer()) == null) {
            if (System.nanoTime() > deadline) fail("input queue stalled");
            Thread.sleep(1);
        }
        if (end) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
        else { input.ensureSpaceForWrite(4); input.data.putInt(123); input.flip(); input.timeUs = pts; }
        decoder.queueInputBuffer(input);
    }

    private static List<Long> drain(Bvc2Decoder decoder) throws Exception {
        List<Long> times = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            VideoDecoderOutputBuffer output = decoder.dequeueOutputBuffer();
            if (output == null) { Thread.sleep(1); continue; }
            boolean end = output.isEndOfStream();
            if (!end) times.add(output.timeUs);
            output.release();
            if (end) return times;
        }
        throw new AssertionError("EOS was not drained");
    }

    private static final class FakeBackend implements Bvc2Decoder.Backend {
        final ArrayDeque<Long> ready = new ArrayDeque<>();
        final ArrayList<Long> delayed = new ArrayList<>();
        final ArrayList<Long> submitted = new ArrayList<>();
        boolean rejectFirst, emitImmediately, eos;
        volatile boolean closed;
        int endCalls, flushCalls;
        CountDownLatch entered, resume;

        @Override public boolean send(ByteBuffer data, long pts, boolean end) {
            if (end) {
                endCalls++; delayed.sort(Long::compare); ready.addAll(delayed); delayed.clear(); eos = true;
            } else {
                submitted.add(pts);
                if (rejectFirst) { rejectFirst = false; ready.add(1000L); return false; }
                if (emitImmediately) ready.add(pts); else delayed.add(pts);
            }
            return true;
        }

        @Override public int receive(VideoDecoderOutputBuffer output) throws DecoderException {
            Long pts = ready.poll();
            if (pts == null) return eos ? -1 : 0;
            if (entered != null) {
                entered.countDown();
                try { if (!resume.await(2, TimeUnit.SECONDS)) throw new DecoderException("blocked test"); }
                catch (InterruptedException e) { throw new DecoderException(e); }
            }
            output.timeUs = pts;
            return 1;
        }

        @Override public void flush() { flushCalls++; ready.clear(); delayed.clear(); eos = false; }
        @Override public void close() { closed = true; }
    }
}
