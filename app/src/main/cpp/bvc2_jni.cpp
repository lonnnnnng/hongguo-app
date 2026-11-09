// SPDX-License-Identifier: GPL-3.0-only
// long: ByteVC2 软件解码桥，只接收已经解密的压缩视频样本。
#include <jni.h>
#include <android/native_window_jni.h>
#include "bvc2_surface.h"
#include <algorithm>
#include <cerrno>
#include <cstring>
#include <string>
extern "C" {
#include "libavcodec/avcodec.h"
#include "libavutil/imgutils.h"
#include "libswscale/swscale.h"
}

namespace {
struct Decoder {
    AVCodecContext* codec = nullptr;
    AVFrame* frame = nullptr;
    AVFrame* converted = nullptr;
    SwsContext* scaler = nullptr;
    ~Decoder() {
        sws_freeContext(scaler);
        av_frame_free(&converted);
        av_frame_free(&frame);
        avcodec_free_context(&codec);
    }
};
jmethodID initYuv;
jfieldID dataField, ptsField, widthField, heightField, colorField, rotationField, rangeField;
jclass exceptionClass;
void fail(JNIEnv* env, const char* operation, int code = 0) {
    char error[AV_ERROR_MAX_STRING_SIZE] = {};
    if (code) av_strerror(code, error, sizeof(error));
    std::string message = std::string("ByteVC2 ") + operation + (code ? ": " : "") + error;
    env->ThrowNew(exceptionClass, message.c_str());
}
Decoder* decoder(jlong handle) { return reinterpret_cast<Decoder*>(handle); }
}

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass output = env->FindClass("androidx/media3/decoder/VideoDecoderOutputBuffer");
    jclass exception = env->FindClass("androidx/media3/decoder/DecoderException");
    jclass bvc2Output = env->FindClass("com/duanju/player/playback/Bvc2OutputBuffer");
    if (!output || !exception || !bvc2Output) return JNI_ERR;
    exceptionClass = static_cast<jclass>(env->NewGlobalRef(exception));
    initYuv = env->GetMethodID(output, "initForYuvFrame", "(IIIII)Z");
    dataField = env->GetFieldID(output, "data", "Ljava/nio/ByteBuffer;");
    ptsField = env->GetFieldID(output, "timeUs", "J");
    widthField = env->GetFieldID(bvc2Output, "frameWidth", "I");
    heightField = env->GetFieldID(bvc2Output, "frameHeight", "I");
    rotationField = env->GetFieldID(bvc2Output, "rotationDegrees", "I");
    rangeField = env->GetFieldID(bvc2Output, "fullRange", "Z");
    colorField = env->GetFieldID(output, "colorspace", "I");
    if (env->ExceptionCheck()) return JNI_ERR;
    // long: 解码错误由 JNI 返回到播放器，避免 native 库把每帧日志刷满系统缓冲。
    av_log_set_level(AV_LOG_ERROR);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeCreate(JNIEnv* env, jclass, jint threads) {
    auto* d = new Decoder();
    const AVCodec* codec = avcodec_find_decoder_by_name("bvc2");
    if (!codec) { delete d; fail(env, "decoder missing"); return 0; }
    d->codec = avcodec_alloc_context3(codec);
    d->frame = av_frame_alloc();
    d->converted = av_frame_alloc();
    if (!d->codec || !d->frame || !d->converted) { delete d; fail(env, "allocation", AVERROR(ENOMEM)); return 0; }
    d->codec->thread_count = std::max(1, std::min(threads, 8));
    d->codec->pkt_timebase = AVRational{1, 1000000};
    d->codec->max_pixels = 16777216;
    int result = avcodec_open2(d->codec, codec, nullptr);
    if (result < 0) { delete d; fail(env, "open", result); return 0; }
    return reinterpret_cast<jlong>(d);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeSend(JNIEnv* env, jclass, jlong handle,
        jobject data, jint size, jlong pts, jboolean end) {
    Decoder* d = decoder(handle);
    if (!d) { fail(env, "closed"); return false; }
    AVPacket* packet = nullptr;
    if (!end) {
        auto* source = static_cast<uint8_t*>(env->GetDirectBufferAddress(data));
        jlong capacity = env->GetDirectBufferCapacity(data);
        if (!source || size <= 0 || size > capacity || size > 32 * 1024 * 1024) { fail(env, "invalid packet"); return false; }
        packet = av_packet_alloc();
        int result = packet ? av_new_packet(packet, size) : AVERROR(ENOMEM);
        if (result < 0) { av_packet_free(&packet); fail(env, "packet allocation", result); return false; }
        // long: native 异步解码可能保留输入；复制到引用计数包并由 av_new_packet 提供64字节零填充。
        std::memcpy(packet->data, source, size);
        packet->pts = pts;
        packet->dts = AV_NOPTS_VALUE;
    }
    int result = avcodec_send_packet(d->codec, packet);
    av_packet_free(&packet);
    if (result == AVERROR(EAGAIN)) return false;
    if (result < 0) { fail(env, "send", result); return false; }
    return true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeReceive(JNIEnv* env, jclass, jlong handle, jobject output) {
    Decoder* d = decoder(handle);
    if (!d) { fail(env, "closed"); return 0; }
    av_frame_unref(d->frame);
    int result = avcodec_receive_frame(d->codec, d->frame);
    if (result == AVERROR(EAGAIN)) return 0;
    if (result == AVERROR_EOF) return -1;
    if (result < 0) { fail(env, "receive", result); return 0; }
    AVFrame* frame = d->frame;
    int w = frame->width, h = frame->height;
    if (w <= 0 || h <= 0 || w > 8192 || h > 8192 || int64_t(w)*h > 16777216 || frame->pts == AV_NOPTS_VALUE) {
        fail(env, "invalid frame dimensions or timestamp"); return 0;
    }
    if (frame->format != AV_PIX_FMT_YUV420P) {
        // long: 高位深/非420输出先规范为8位420，不能把不同像素布局当作I420直接拷贝。
        if (d->converted->width != w || d->converted->height != h) {
            av_frame_unref(d->converted);
            d->converted->format = AV_PIX_FMT_YUV420P;
            d->converted->width = w; d->converted->height = h;
            result = av_frame_get_buffer(d->converted, 32);
            if (result < 0) { fail(env, "conversion allocation", result); return 0; }
        }
        d->scaler = sws_getCachedContext(d->scaler, w, h, static_cast<AVPixelFormat>(frame->format),
                w, h, AV_PIX_FMT_YUV420P, SWS_BILINEAR, nullptr, nullptr, nullptr);
        if (!d->scaler) { fail(env, "unsupported pixel format"); return 0; }
        int color = frame->colorspace == AVCOL_SPC_BT709 ? SWS_CS_ITU709 :
                (frame->colorspace == AVCOL_SPC_BT2020_NCL ? SWS_CS_BT2020 : SWS_CS_ITU601);
        int full = frame->color_range == AVCOL_RANGE_JPEG;
        const int* coefficients = sws_getCoefficients(color);
        sws_setColorspaceDetails(d->scaler, coefficients, full, coefficients, full, 0, 1 << 16, 1 << 16);
        result = sws_scale(d->scaler, frame->data, frame->linesize, 0, h, d->converted->data, d->converted->linesize);
        if (result != h) { fail(env, "pixel conversion", result); return 0; }
        frame = d->converted;
    }
    int colorspace = d->frame->colorspace == AVCOL_SPC_BT709 ? 2 :
            (d->frame->colorspace == AVCOL_SPC_BT2020_NCL ? 3 : 1);
    int uvWidth = (w + 1) / 2, uvHeight = (h + 1) / 2;
    bool initialized = env->CallBooleanMethod(output, initYuv, w, h, w, uvWidth, colorspace);
    if (env->ExceptionCheck()) return 0;
    if (!initialized) { fail(env, "YUV allocation"); return 0; }
    jobject byteBuffer = env->GetObjectField(output, dataField);
    auto* target = static_cast<uint8_t*>(env->GetDirectBufferAddress(byteBuffer));
    if (!target) { env->DeleteLocalRef(byteBuffer); fail(env, "YUV buffer missing"); return 0; }
    for (int plane = 0; plane < 3; plane++) {
        int width = plane ? uvWidth : w, height = plane ? uvHeight : h;
        for (int row = 0; row < height; row++) {
            std::memcpy(target, frame->data[plane] + row * frame->linesize[plane], width);
            target += width;
        }
    }
    env->SetLongField(output, ptsField, d->frame->pts);
    env->SetIntField(output, widthField, w);
    env->SetIntField(output, heightField, h);
    env->SetBooleanField(output, rangeField, d->frame->color_range == AVCOL_RANGE_JPEG);
    env->DeleteLocalRef(byteBuffer);
    return 1;
}

extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeFlush(JNIEnv*, jclass, jlong handle) {
    Decoder* d = decoder(handle);
    if (d) { avcodec_flush_buffers(d->codec); av_frame_unref(d->frame); }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeClose(JNIEnv*, jclass, jlong handle) { delete decoder(handle); }

extern "C" JNIEXPORT jlong JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeCreateSurface(JNIEnv*, jclass) {
    return reinterpret_cast<jlong>(new Bvc2Surface());
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeReleaseSurface(JNIEnv* env, jclass, jlong handle) {
    auto* renderer = reinterpret_cast<Bvc2Surface*>(handle);
    if (renderer) { renderer->close(env); delete renderer; }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_Bvc2Native_nativeRender(JNIEnv* env, jclass, jlong handle, jobject output, jobject surface) {
    auto* renderer = reinterpret_cast<Bvc2Surface*>(handle);
    int w = env->GetIntField(output, widthField), h = env->GetIntField(output, heightField);
    jobject bytes = env->GetObjectField(output, dataField);
    auto* source = static_cast<uint8_t*>(env->GetDirectBufferAddress(bytes));
    int uvWidth = (w + 1) / 2, uvHeight = (h + 1) / 2;
    if (!renderer || !source || w <= 0 || h <= 0 || env->GetDirectBufferCapacity(bytes) < int64_t(w)*h + 2LL*uvWidth*uvHeight) {
        env->DeleteLocalRef(bytes); fail(env, "render buffer invalid"); return;
    }
    int colorspace = env->GetIntField(output, colorField);
    int rotation = env->GetIntField(output, rotationField);
    bool fullRange = env->GetBooleanField(output, rangeField);
    bool ok = renderer->render(env, surface, source, w, h, colorspace, rotation, fullRange);
    env->DeleteLocalRef(bytes);
    if (!ok) fail(env, "EGL surface render");
}
