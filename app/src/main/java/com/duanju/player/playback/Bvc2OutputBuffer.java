package com.duanju.player.playback;

import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.VideoDecoderOutputBuffer;

/** long: 展示尺寸与原始YUV尺寸分开，旋转或非方形像素不能改变平面内存的读取边界。 */
@UnstableApi
final class Bvc2OutputBuffer extends VideoDecoderOutputBuffer {
    public int frameWidth, frameHeight, rotationDegrees;
    public boolean fullRange;

    Bvc2OutputBuffer(Owner<VideoDecoderOutputBuffer> owner) { super(owner); }

    void configureDisplay(Format format) {
        rotationDegrees = format == null ? 0 : ((format.rotationDegrees % 360) + 360) % 360;
        float ratio = format == null ? 1 : format.pixelWidthHeightRatio;
        if (!Float.isFinite(ratio) || ratio <= 0) ratio = 1;
        int displayWidth = Math.max(1, Math.round(frameWidth * ratio));
        width = rotationDegrees % 180 == 90 ? frameHeight : displayWidth;
        height = rotationDegrees % 180 == 90 ? displayWidth : frameHeight;
    }
}
