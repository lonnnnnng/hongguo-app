// SPDX-License-Identifier: GPL-3.0-only
#include "media_session.h"
#include "media_range.h"
#include <jni.h>
#include <cmath>
#include <map>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <vector>
extern "C" {
#include "libavutil/base64.h"
#include "libavutil/display.h"
}

namespace {
struct Entry { hongguo::MediaSession session; std::mutex operation; };
std::mutex registryLock;
std::map<jlong, std::shared_ptr<Entry>> registry;
std::map<jlong, std::shared_ptr<hongguo::MediaCache>> caches;
jlong nextHandle = 1;
std::shared_ptr<Entry> acquire(jlong id) {
    std::lock_guard<std::mutex> lock(registryLock);
    auto found = registry.find(id);
    if (found == registry.end()) throw std::runtime_error("媒体会话已关闭");
    return found->second;
}
std::shared_ptr<hongguo::MediaCache> acquireCache(jlong id) {
    std::lock_guard<std::mutex> lock(registryLock);
    auto found = caches.find(id);
    if (found == caches.end()) throw std::runtime_error("播放缓存已关闭");
    return found->second;
}
void fail(JNIEnv* env, const std::exception& error) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
}
std::string string(JNIEnv* env, jstring value) {
    if (!value) return "";
    const char* text = env->GetStringUTFChars(value, nullptr);
    if (!text) throw std::bad_alloc();
    std::string result(text);
    env->ReleaseStringUTFChars(value, text);
    return result;
}
std::string extra(const AVCodecParameters* par) {
    if (par->extradata_size < 0 || par->extradata_size > 1024 * 1024) throw std::runtime_error("轨道配置大小异常");
    if (!par->extradata_size) return "";
    std::vector<char> encoded(AV_BASE64_SIZE(par->extradata_size));
    if (!av_base64_encode(encoded.data(), encoded.size(), par->extradata, par->extradata_size)) throw std::runtime_error("轨道配置编码失败");
    return encoded.data();
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCreate(JNIEnv* env, jclass) {
    try {
        auto entry = std::make_shared<Entry>();
        std::lock_guard<std::mutex> lock(registryLock);
        jlong id = nextHandle++;
        registry.emplace(id, std::move(entry));
        return id;
    } catch (const std::exception& error) { fail(env, error); return 0; }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeOpen(JNIEnv* env, jclass, jlong id, jstring url, jstring spade, jstring ca) {
    try { auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation);
        entry->session.open(string(env, url), string(env, spade), string(env, ca));
    } catch (const std::exception& error) { fail(env, error); }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeOpenCached(JNIEnv* env, jclass, jlong id, jstring url, jstring spade, jstring ca, jlong cache, jboolean background) {
    try { auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation);
        entry->session.open(string(env, url), string(env, spade), string(env, ca), cache ? acquireCache(cache) : nullptr, background);
    } catch (const std::exception& error) { fail(env, error); }
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCompleteCache(JNIEnv* env, jclass, jlong id) {
    try { auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation);
        return env->NewStringUTF(entry->session.completeCache().c_str());
    } catch (const std::exception& error) { fail(env, error); return nullptr; }
}
extern "C" JNIEXPORT jlong JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCacheCreate(JNIEnv* env, jclass, jstring path, jstring url, jlong limit) {
    try {
        auto cache = std::make_shared<hongguo::MediaCache>(string(env, path), string(env, url), limit);
        std::lock_guard<std::mutex> lock(registryLock);
        jlong id = nextHandle++; caches.emplace(id, std::move(cache)); return id;
    } catch (const std::exception& error) { fail(env, error); return 0; }
}
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCacheStatus(JNIEnv* env, jclass, jlong id) {
    try {
        auto values = acquireCache(id)->status();
        jlong numbers[] = {values[0], values[1], values[2]};
        auto result = env->NewLongArray(3);
        if (result) env->SetLongArrayRegion(result, 0, 3, numbers);
        return result;
    } catch (const std::exception& error) { fail(env, error); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCacheClose(JNIEnv*, jclass, jlong id) {
    std::lock_guard<std::mutex> lock(registryLock); caches.erase(id);
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeAllowBackground(JNIEnv*, jclass, jboolean allowed) {
    hongguo::MediaRange::allowBackground(allowed);
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeMetadata(JNIEnv* env, jclass, jlong id) {
    try {
        auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation);
        auto* format = entry->session.format();
        if (!format) throw std::runtime_error("媒体尚未打开");
        int64_t duration = 0;
        std::ostringstream tracks;
        for (unsigned i = 0; i < format->nb_streams; ++i) {
            const auto* stream = format->streams[i]; const auto* par = stream->codecpar;
            if (stream->duration != AV_NOPTS_VALUE) duration = std::max(duration, av_rescale_q(stream->duration, stream->time_base, AV_TIME_BASE_Q));
            int rotation = 0;
            auto* display = av_packet_side_data_get(par->coded_side_data, par->nb_coded_side_data, AV_PKT_DATA_DISPLAYMATRIX);
            if (display && display->size >= 9 * sizeof(int32_t)) {
                double angle = -av_display_rotation_get(reinterpret_cast<int32_t*>(display->data));
                if (std::isfinite(angle)) rotation = (static_cast<int>(std::round(angle)) % 360 + 360) % 360;
            }
            AVRational sar = par->sample_aspect_ratio.num > 0 ? par->sample_aspect_ratio : stream->sample_aspect_ratio;
            if (i) tracks << ',';
            tracks << "{\"index\":" << i << ",\"codec\":\"" << avcodec_get_name(par->codec_id)
                << "\",\"width\":" << par->width << ",\"height\":" << par->height << ",\"rotation\":" << rotation
                << ",\"sarNum\":" << sar.num << ",\"sarDen\":" << sar.den
                << ",\"rate\":" << par->sample_rate << ",\"channels\":" << par->ch_layout.nb_channels
                << ",\"extra\":\"" << extra(par) << "\"}";
        }
        std::string json = "{\"durationUs\":" + std::to_string(duration) + ",\"totalBytes\":" + std::to_string(entry->session.totalBytes()) + ",\"tracks\":[" + tracks.str() + "]}";
        return env->NewStringUTF(json.c_str());
    } catch (const std::exception& error) { fail(env, error); return nullptr; }
}
extern "C" JNIEXPORT jobject JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeRead(JNIEnv* env, jclass, jlong id) {
    try {
        auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation);
        auto free = [](AVPacket* packet) { av_packet_free(&packet); };
        std::unique_ptr<AVPacket, decltype(free)> packet(av_packet_alloc(), free);
        if (!packet) throw std::bad_alloc();
        if (!entry->session.read(packet.get())) return nullptr;
        if (packet->size < 0 || packet->size > 32 * 1024 * 1024) throw std::runtime_error("媒体样本大小异常");
        if (packet->pts == AV_NOPTS_VALUE) throw std::runtime_error("媒体样本缺少时间戳");
        auto* stream = entry->session.format()->streams[packet->stream_index];
        jlong timeUs = av_rescale_q(packet->pts, stream->time_base, AV_TIME_BASE_Q);
        jbyteArray bytes = env->NewByteArray(packet->size);
        if (!bytes) return nullptr;
        env->SetByteArrayRegion(bytes, 0, packet->size, reinterpret_cast<jbyte*>(packet->data));
        jclass clazz = env->FindClass("com/duanju/player/playback/LibrempegSession$Packet");
        jmethodID constructor = env->GetMethodID(clazz, "<init>", "(IJI[B)V");
        jobject result = env->NewObject(clazz, constructor, packet->stream_index, timeUs, packet->flags, bytes);
        env->DeleteLocalRef(bytes); env->DeleteLocalRef(clazz);
        return result;
    } catch (const std::exception& error) { fail(env, error); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeSeek(JNIEnv* env, jclass, jlong id, jlong timeUs) {
    try { auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation); entry->session.seek(timeUs); }
    catch (const std::exception& error) { fail(env, error); }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeRemux(JNIEnv* env, jclass, jlong id, jstring path) {
    try { auto entry = acquire(id); std::lock_guard<std::mutex> lock(entry->operation); entry->session.remux(string(env, path)); }
    catch (const std::exception& error) { fail(env, error); }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeCancel(JNIEnv*, jclass, jlong id) {
    try { acquire(id)->session.cancel(); } catch (const std::exception&) { }
}
extern "C" JNIEXPORT void JNICALL
Java_com_duanju_player_playback_LibrempegSession_nativeClose(JNIEnv*, jclass, jlong id) {
    // long: 取消不等待 operation 锁，shared_ptr 让最后一个在途调用退出后才销毁 demux/AVIO。
    std::shared_ptr<Entry> removed;
    { std::lock_guard<std::mutex> lock(registryLock);
      auto found = registry.find(id); if (found == registry.end()) return;
      removed = found->second; registry.erase(found); }
    removed->session.cancel();
}
