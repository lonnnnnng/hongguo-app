// SPDX-License-Identifier: GPL-3.0-only
// spade_a derivation adapted from NativeMediaCrypto.kt (hongguoTV/drpys); see THIRD_PARTY_NOTICES.md.
#include "media_session.h"
#include "media_range.h"
#include <algorithm>
#include <cerrno>
#include <memory>
#include <stdexcept>
#include <vector>
extern "C" {
#include "libavutil/base64.h"
#include "libavutil/error.h"
#include "libavutil/mem.h"
}

namespace hongguo {
namespace {
void checked(int result, const char* operation) {
    if (result >= 0) return;
    char message[AV_ERROR_MAX_STRING_SIZE]{};
    av_strerror(result, message, sizeof(message));
    // long: 只带操作和错误码，签名 URL 与内容密钥不能通过底层异常进入 UI 或发布日志。
    throw std::runtime_error(std::string(operation) + ": " + message);
}
struct Options {
    AVDictionary* value = nullptr;
    ~Options() { av_dict_free(&value); }
    void set(const char* key, const char* value) { checked(av_dict_set(&this->value, key, value, 0), "设置媒体选项"); }
};
struct Output {
    AVFormatContext* value = nullptr;
    ~Output() {
        if (!value) return;
        if (!(value->oformat->flags & AVFMT_NOFILE)) avio_closep(&value->pb);
        avformat_free_context(value);
    }
};
int hexDigit(char value) {
    if (value >= '0' && value <= '9') return value - '0';
    if (value >= 'a' && value <= 'f') return value - 'a' + 10;
    if (value >= 'A' && value <= 'F') return value - 'A' + 10;
    throw std::runtime_error("内容密钥格式异常");
}
}

std::array<uint8_t, 16> MediaSession::deriveKey(const std::string& spade) {
    if (spade.size() < 4 || spade.size() > 65536) throw std::runtime_error("内容密钥长度异常");
    std::vector<uint8_t> raw(spade.size());
    int size = av_base64_decode(raw.data(), spade.c_str(), static_cast<int>(raw.size()));
    if (size < 3) throw std::runtime_error("内容密钥格式异常");
    int length = std::min(size - (raw[0] ^ raw[1] ^ raw[2]) + 47, size - 1);
    if (length < 33) throw std::runtime_error("内容密钥格式异常");
    uint8_t previous[2] = {246, 85};
    std::array<char, 33> decoded{};
    // long: spade_a 是上游密钥包装，先还原 ASCII hex，再将内容密钥交给 MOV/CENC demuxer。
    for (int i = 0; i < 33; ++i) {
        uint8_t old = raw[i + 1];
        decoded[i] = static_cast<char>(-21 - __builtin_popcount(static_cast<unsigned>(i)) + (previous[i & 1] ^ old));
        previous[i & 1] = old;
    }
    std::array<uint8_t, 16> key{};
    for (int i = 0; i < 16; ++i) key[i] = static_cast<uint8_t>((hexDigit(decoded[1 + 2 * i]) << 4) | hexDigit(decoded[2 + 2 * i]));
    std::fill(raw.begin(), raw.end(), 0);
    std::fill(decoded.begin(), decoded.end(), 0);
    return key;
}

MediaSession::MediaSession() = default;
MediaSession::~MediaSession() { avformat_close_input(&input_); }
int64_t MediaSession::totalBytes() const { return range_ ? range_->total() : input_ && input_->pb ? avio_size(input_->pb) : 0; }
int MediaSession::interrupted(void* opaque) { return static_cast<MediaSession*>(opaque)->cancelled_.load() ? 1 : 0; }
void MediaSession::checkCancelled() const { if (cancelled_.load()) throw std::runtime_error("媒体任务已取消"); }

void MediaSession::open(const std::string& location, const std::string& spade, const std::string& caFile,
    std::shared_ptr<MediaCache> cache, bool background) {
    checkCancelled();
    if (input_) throw std::runtime_error("媒体会话已打开");
    // long: 离线转封装同样持有原始文件的所有权，用户切集取消时等最后一个读盘调用退出再删除。
    cacheOwner_ = cache;
    input_ = avformat_alloc_context();
    if (!input_) throw std::bad_alloc();
    input_->interrupt_callback = {interrupted, this};
    if (location.rfind("https://", 0) == 0 || location.rfind("http://", 0) == 0) {
        range_ = std::make_unique<MediaRange>(location, caFile, cancelled_, std::move(cache), background);
        input_->pb = range_->io();
        input_->flags |= AVFMT_FLAG_CUSTOM_IO;
    }
    Options options;
    options.set("protocol_whitelist", "file");
    options.set("enable_drefs", "0");
    options.set("export_all", "0");
    if (!spade.empty()) {
        auto key = deriveKey(spade);
        constexpr char digits[] = "0123456789abcdef";
        std::array<char, 33> value{};
        for (size_t i = 0; i < key.size(); ++i) { value[i * 2] = digits[key[i] >> 4]; value[i * 2 + 1] = digits[key[i] & 15]; }
        options.set("decryption_key", value.data());
        std::fill(value.begin(), value.end(), 0);
        std::fill(key.begin(), key.end(), 0);
    }
    int opened = avformat_open_input(&input_, range_ ? nullptr : location.c_str(), av_find_input_format("mov"), &options.value);
    if (range_) range_->throwIfFailed();
    checked(opened, "打开媒体索引");
    // long: 不调用 find_stream_info 触发首播软解；非分片 MP4 的轨道与 seek 表由 moov 提供。
    if (!input_->nb_streams || input_->nb_streams > 16) throw std::runtime_error("媒体轨道数量异常");
    checkCancelled();
}

std::string MediaSession::completeCache() {
    checkCancelled();
    if (!range_) throw std::runtime_error("媒体不是在线分段源");
    return range_->completeCache();
}

bool MediaSession::read(AVPacket* packet) {
    checkCancelled();
    if (!input_) throw std::runtime_error("媒体尚未打开");
    av_packet_unref(packet);
    int result = av_read_frame(input_, packet);
    if (range_) range_->throwIfFailed();
    checkCancelled();
    if (result == AVERROR_EOF) {
        // long: demuxer 可能将读取失败折叠为 EOF；不能把失败的尾段当成完整缓存发布。
        if (input_->pb && input_->pb->error < 0 && input_->pb->error != AVERROR_EOF)
            checked(input_->pb->error, "媒体尾段读取失败");
        return false;
    }
    checked(result, "读取或解密媒体样本");
    size_t sideSize = 0;
    if (av_packet_get_side_data(packet, AV_PKT_DATA_ENCRYPTION_INFO, &sideSize))
        throw std::runtime_error("媒体样本仍为加密内容");
    return true;
}

void MediaSession::seek(int64_t timeUs) {
    checkCancelled();
    if (!input_ || timeUs < 0) throw std::runtime_error("媒体定位参数异常");
    // long: 从目标之前的同步样本开始解码，最终丢弃目标前画面的职责仍由 Media3 管理。
    int result = avformat_seek_file(input_, -1, INT64_MIN, timeUs, timeUs, 0);
    if (range_) range_->throwIfFailed();
    checked(result, "定位媒体关键帧");
}

int64_t MediaSession::remux(const std::string& target) {
    checkCancelled();
    if (!input_) throw std::runtime_error("媒体尚未打开");
    Output output;
    checked(avformat_alloc_output_context2(&output.value, nullptr, "mp4", target.c_str()), "创建缓存容器");
    output.value->interrupt_callback = {interrupted, this};
    output.value->avoid_negative_ts = AVFMT_AVOID_NEG_TS_DISABLED;
    for (unsigned i = 0; i < input_->nb_streams; ++i) {
        const auto* source = input_->streams[i];
        if (source->codecpar->codec_type != AVMEDIA_TYPE_VIDEO && source->codecpar->codec_type != AVMEDIA_TYPE_AUDIO)
            throw std::runtime_error("缓存包含不支持的轨道类型");
        auto* stream = avformat_new_stream(output.value, nullptr);
        if (!stream) throw std::bad_alloc();
        checked(avcodec_parameters_copy(stream->codecpar, source->codecpar), "复制缓存轨道");
        // long: 明文成品不能携带原 DRM 初始化声明，压缩样本和原编码保持不变。
        av_packet_side_data_remove(stream->codecpar->coded_side_data, &stream->codecpar->nb_coded_side_data, AV_PKT_DATA_ENCRYPTION_INIT_INFO);
        stream->codecpar->codec_tag = 0;
        stream->time_base = source->time_base;
        stream->avg_frame_rate = source->avg_frame_rate;
        stream->sample_aspect_ratio = source->sample_aspect_ratio;
        stream->disposition = source->disposition;
    }
    Options options;
    options.set("movflags", "+faststart");
    checked(avio_open2(&output.value->pb, target.c_str(), AVIO_FLAG_WRITE, &output.value->interrupt_callback, nullptr), "打开缓存临时文件");
    checked(avformat_write_header(output.value, &options.value), "写入缓存轨道");
    auto freePacket = [](AVPacket* packet) { av_packet_free(&packet); };
    std::unique_ptr<AVPacket, decltype(freePacket)> packet(av_packet_alloc(), freePacket);
    if (!packet) throw std::bad_alloc();
    int64_t count = 0;
    while (read(packet.get())) {
        const int index = packet->stream_index;
        av_packet_rescale_ts(packet.get(), input_->streams[index]->time_base, output.value->streams[index]->time_base);
        packet->pos = -1;
        checked(av_interleaved_write_frame(output.value, packet.get()), "写入缓存样本");
        ++count;
    }
    checkCancelled();
    if (!count) throw std::runtime_error("媒体没有可缓存的样本");
    checked(av_write_trailer(output.value), "完成缓存索引");
    checked(avio_closep(&output.value->pb), "关闭缓存文件");
    checkCancelled();
    // long: 原生层只完成临时文件；fsync、取消锁和原子发布仍由现有 CacheDownload 控制。
    return count;
}
}
