package com.duanju.player.playback;

import android.os.Handler;
import android.view.Surface;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.CryptoConfig;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import androidx.media3.exoplayer.RendererCapabilities;
import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.exoplayer.video.DecoderVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;

/** long: 只承接 BVC2 视频，音频时钟、seek、丢帧和倍速仍由 Media3 统一调度。 */
@UnstableApi
public final class Bvc2VideoRenderer extends DecoderVideoRenderer {
    public static final String MIME_TYPE = "video/x-bytevc2";
    private Bvc2Decoder decoder;
    private long surfaceRenderer;

    public Bvc2VideoRenderer(Handler handler, VideoRendererEventListener listener) {
        super(5000, handler, listener, 50);
    }

    @Override public String getName() { return "Bvc2VideoRenderer"; }

    @Override public int supportsFormat(Format format) {
        if (!MIME_TYPE.equals(format.sampleMimeType) || !Bvc2Native.isAvailable()) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE);
        if (format.cryptoType != C.CRYPTO_TYPE_NONE) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM);
        return RendererCapabilities.create(C.FORMAT_HANDLED, ADAPTIVE_NOT_SEAMLESS, TUNNELING_NOT_SUPPORTED);
    }

    @Override protected Bvc2Decoder createDecoder(Format format, @Nullable CryptoConfig cryptoConfig) throws DecoderException {
        decoder = new Bvc2Decoder();
        return decoder;
    }

    @Override protected void renderOutputBufferToSurface(VideoDecoderOutputBuffer output, Surface surface) throws DecoderException {
        // long: 输出帧拥有独立 YUV 内存，native codec flush/release 不会使待显示帧悬空。
        if (surfaceRenderer == 0) surfaceRenderer = Bvc2Native.nativeCreateSurface();
        try { Bvc2Native.render(surfaceRenderer, output, surface); } finally { output.release(); }
    }

    @Override protected void setDecoderOutputMode(int mode) {
        if (decoder != null) decoder.setOutputMode(mode);
    }

    private void releaseSurface() {
        if (surfaceRenderer != 0) {
            Bvc2Native.nativeReleaseSurface(surfaceRenderer);
            surfaceRenderer = 0;
        }
    }

    @Override protected void onDisabled() {
        try { super.onDisabled(); } finally { releaseSurface(); decoder = null; }
    }

    @Override public void handleMessage(int type, @Nullable Object message) throws ExoPlaybackException {
        // long: 新Surface接管之前先断开EGL生产者，让下一集的硬解码器能够连接同一窗口。
        if (type == MSG_SET_VIDEO_OUTPUT) releaseSurface();
        super.handleMessage(type, message);
    }
}
