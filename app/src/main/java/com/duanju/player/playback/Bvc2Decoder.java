package com.duanju.player.playback;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;

/** long: BVC2 有重排和延迟输出，必须排空最后的视频帧后才通知 Media3 播放结束。 */
@UnstableApi
final class Bvc2Decoder implements Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, DecoderException> {
    interface Backend {
        boolean send(ByteBuffer data, long ptsUs, boolean end) throws DecoderException;
        // 1=视频帧，0=需要更多输入，-1=所有延迟帧已排空。
        int receive(VideoDecoderOutputBuffer output) throws DecoderException;
        void flush();
        void close();
    }

    private final Object lock = new Object();
    private final ArrayDeque<DecoderInputBuffer> availableInputs = new ArrayDeque<>();
    private final ArrayDeque<DecoderInputBuffer> inputs = new ArrayDeque<>();
    private final ArrayDeque<VideoDecoderOutputBuffer> availableOutputs = new ArrayDeque<>();
    private final ArrayDeque<VideoDecoderOutputBuffer> outputs = new ArrayDeque<>();
    private final Backend backend;
    private final Thread thread;
    private DecoderInputBuffer dequeuedInput;
    private DecoderException failure;
    private long generation;
    private long outputStartUs = C.TIME_UNSET;
    private int skipped;
    private int outputMode = C.VIDEO_OUTPUT_MODE_NONE;
    private boolean released;

    Bvc2Decoder() throws DecoderException { this(new Bvc2Native()); }

    Bvc2Decoder(Backend backend) {
        this.backend = backend;
        for (int i = 0; i < 8; i++) availableInputs.add(new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT));
        for (int i = 0; i < 6; i++) availableOutputs.add(new Bvc2OutputBuffer(this::releaseOutput));
        thread = new Thread(this::decodeLoop, "Hongguo:Bvc2");
        thread.start();
    }

    @Override public String getName() { return "librempeg-bvc2"; }

    @Override public void setOutputStartTimeUs(long timeUs) {
        synchronized (lock) { outputStartUs = timeUs; }
    }

    void setOutputMode(int mode) { synchronized (lock) { outputMode = mode; } }

    private void checkFailure() throws DecoderException {
        if (failure != null) throw failure;
    }

    @Override public DecoderInputBuffer dequeueInputBuffer() throws DecoderException {
        synchronized (lock) {
            checkFailure();
            if (dequeuedInput != null) throw new IllegalStateException("输入缓冲尚未归还");
            dequeuedInput = availableInputs.poll();
            return dequeuedInput;
        }
    }

    @Override public void queueInputBuffer(DecoderInputBuffer input) throws DecoderException {
        synchronized (lock) {
            checkFailure();
            if (input != dequeuedInput) throw new IllegalArgumentException("输入缓冲归属错误");
            inputs.add(input);
            dequeuedInput = null;
            lock.notifyAll();
        }
    }

    @Override public VideoDecoderOutputBuffer dequeueOutputBuffer() throws DecoderException {
        synchronized (lock) { checkFailure(); return outputs.poll(); }
    }

    private void recycleInput(DecoderInputBuffer input) { input.clear(); availableInputs.add(input); }
    private void recycleOutput(VideoDecoderOutputBuffer output) { output.clear(); availableOutputs.add(output); }

    private void releaseOutput(VideoDecoderOutputBuffer output) {
        synchronized (lock) { recycleOutput(output); lock.notifyAll(); }
    }

    @Override public void flush() {
        synchronized (lock) {
            // long: seek 的旧帧即使正由 native 输出也要按代次丢弃，不能污染新时间轴。
            generation++;
            outputStartUs = C.TIME_UNSET;
            skipped = 0;
            if (dequeuedInput != null) { recycleInput(dequeuedInput); dequeuedInput = null; }
            while (!inputs.isEmpty()) recycleInput(inputs.remove());
            while (!outputs.isEmpty()) recycleOutput(outputs.remove());
            lock.notifyAll();
        }
    }

    @Override public void release() {
        synchronized (lock) { released = true; lock.notifyAll(); }
        // long: codec 只由解码线程访问，退出时等待它释放，避免销毁与在途解码并发。
        boolean interrupted = false;
        while (thread.isAlive()) {
            try { thread.join(); } catch (InterruptedException error) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void decodeLoop() {
        DecoderInputBuffer pending = null;
        VideoDecoderOutputBuffer spare = null;
        long epoch = 0;
        boolean receive = false;
        boolean draining = false;
        Format format = null;
        try {
            while (true) {
                boolean reset = false;
                synchronized (lock) {
                    while (!released && generation == epoch
                            && ((receive && availableOutputs.isEmpty()) || (!receive && pending == null && inputs.isEmpty()))) lock.wait();
                    if (released) break;
                    if (epoch != generation) {
                        epoch = generation;
                        if (pending != null) { recycleInput(pending); pending = null; }
                        if (spare != null) { recycleOutput(spare); spare = null; }
                        receive = false;
                        draining = false;
                        reset = true;
                    } else if (receive) {
                        spare = availableOutputs.remove();
                    } else if (pending == null) {
                        pending = inputs.remove();
                    }
                }
                if (reset) { backend.flush(); continue; }
                if (receive) {
                    int status = backend.receive(spare);
                    synchronized (lock) {
                        if (generation != epoch || released) {
                            recycleOutput(spare);
                        } else if (status == 1) {
                            if (outputStartUs != C.TIME_UNSET && spare.timeUs < outputStartUs) {
                                skipped++;
                                recycleOutput(spare);
                            } else {
                                spare.mode = outputMode;
                                spare.format = format;
                                ((Bvc2OutputBuffer) spare).configureDisplay(format);
                                spare.skippedOutputBufferCount = skipped;
                                skipped = 0;
                                outputs.add(spare);
                            }
                        } else if (status == -1) {
                            if (!draining) throw new DecoderException("ByteVC2 提前结束");
                            spare.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                            spare.skippedOutputBufferCount = skipped;
                            skipped = 0;
                            outputs.add(spare);
                            receive = false;
                            draining = false;
                        } else {
                            recycleOutput(spare);
                            if (draining) throw new DecoderException("ByteVC2 排空时仍请求输入");
                            receive = false;
                        }
                        spare = null;
                    }
                } else if (pending != null) {
                    boolean end = pending.isEndOfStream();
                    if (pending.format != null) format = pending.format;
                    // long: EAGAIN 代表输入尚未接受；保留同一缓冲，取走旧输出后重发。
                    boolean accepted = backend.send(end ? null : pending.data, pending.timeUs, end);
                    synchronized (lock) {
                        if (accepted) { recycleInput(pending); pending = null; draining = end; }
                        receive = true;
                    }
                }
            }
        } catch (Exception | OutOfMemoryError error) {
            synchronized (lock) { failure = error instanceof DecoderException ? (DecoderException) error : new DecoderException("ByteVC2 解码失败", error); }
        } finally {
            backend.close();
        }
    }
}
