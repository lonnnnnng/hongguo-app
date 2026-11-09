package com.duanju.player.playback;

import android.view.Surface;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.nio.ByteBuffer;

/** long: 独立 JNI 库静态封装解码器，避免将 libav* 符号暴露给 App 内其他原生组件。 */
@UnstableApi
final class Bvc2Native implements Bvc2Decoder.Backend {
    private static final boolean AVAILABLE;
    static {
        boolean loaded;
        try { System.loadLibrary("hongguo_bvc2"); loaded = true; }
        catch (UnsatisfiedLinkError error) { loaded = false; }
        AVAILABLE = loaded;
    }
    private long handle;

    static boolean isAvailable() { return AVAILABLE; }

    Bvc2Native() throws DecoderException {
        if (!AVAILABLE) throw new DecoderException("ByteVC2 解码库无法加载");
        handle = nativeCreate(4);
        if (handle == 0) throw new DecoderException("ByteVC2 解码器初始化失败");
    }

    @Override public boolean send(ByteBuffer data, long ptsUs, boolean end) throws DecoderException {
        return nativeSend(handle, data == null ? null : data.slice(), data == null ? 0 : data.remaining(), ptsUs, end);
    }

    @Override public int receive(VideoDecoderOutputBuffer output) throws DecoderException {
        return nativeReceive(handle, output);
    }

    @Override public void flush() { nativeFlush(handle); }
    @Override public void close() { nativeClose(handle); handle = 0; }

    static void render(long renderer, VideoDecoderOutputBuffer output, Surface surface) throws DecoderException {
        nativeRender(renderer, output, surface);
    }

    private static native long nativeCreate(int threads) throws DecoderException;
    private static native boolean nativeSend(long handle, ByteBuffer data, int size, long ptsUs, boolean end) throws DecoderException;
    private static native int nativeReceive(long handle, VideoDecoderOutputBuffer output) throws DecoderException;
    private static native void nativeFlush(long handle);
    private static native void nativeClose(long handle);
    static native long nativeCreateSurface();
    static native void nativeReleaseSurface(long renderer);
    private static native void nativeRender(long renderer, VideoDecoderOutputBuffer output, Surface surface) throws DecoderException;
}
