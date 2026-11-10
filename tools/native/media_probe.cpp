// SPDX-License-Identifier: GPL-3.0-only
// long: 原型使用与 JNI 相同的媒体会话，逐包/逐帧核验可在接入 UI 前发现时间轴和载荷损坏。
#include "media_session.h"
#include "media_range.h"
#include <fstream>
#include <cstdlib>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <vector>
#include <thread>
#include <chrono>
#include <future>
#include <csignal>
#include <sys/resource.h>
extern "C" {
#include "libavcodec/avcodec.h"
#include "libavutil/imgutils.h"
#include "libavutil/sha.h"
}

namespace {
std::string hash(const uint8_t* data, size_t size) {
    AVSHA* sha = av_sha_alloc();
    if (!sha) throw std::bad_alloc();
    av_sha_init(sha, 256);
    av_sha_update(sha, data, size);
    uint8_t digest[32];
    av_sha_final(sha, digest);
    av_free(sha);
    constexpr char hex[] = "0123456789abcdef";
    std::string result;
    for (uint8_t byte : digest) { result += hex[byte >> 4]; result += hex[byte & 15]; }
    return result;
}
void check(int result) { if (result < 0) { char message[AV_ERROR_MAX_STRING_SIZE]; av_strerror(result, message, sizeof(message)); throw std::runtime_error(message); } }
void require(bool valid, const char* message) { if (!valid) throw std::runtime_error(message); }

int cacheProbe(int argc, char** argv) {
    require(argc >= 4, "cache probe needs URL and temporary path");
    std::string mode = argv[1], url = argv[2], path = std::string(argv[3]) + ".range.tmp";
    std::ofstream(path).close();
    auto cache = std::make_shared<hongguo::MediaCache>(path, url, mode == "cache-budget" ? 1 : 1024LL * 1024 * 1024);
    std::atomic<bool> cancelled{false};
    if (mode == "cache-disk") {
        // long: 真实文件系统写入错误比模拟返回值更能证明在线播放不依赖缓存成功。
        std::signal(SIGXFSZ, SIG_IGN);
        rlimit limit{1, 1}; require(setrlimit(RLIMIT_FSIZE, &limit) == 0, "setrlimit failed");
    }
    if (mode == "cache-remux") {
        std::string spade;
        if (argc > 4) { std::ifstream file(argv[4]); std::getline(file, spade); }
        {
            hongguo::MediaSession playing;
            playing.open(url, spade, "", cache);
            AVPacket* packet = av_packet_alloc();
            for (int i = 0; i < 10; ++i) playing.read(packet);
            playing.seek(17300000); playing.read(packet);
            av_packet_free(&packet);
        }
        hongguo::MediaSession fill;
        fill.open(url, spade, "", cache, true);
        auto complete = fill.completeCache();
        hongguo::MediaSession local;
        local.open(complete, spade);
        auto packets = local.remux(argv[3]);
        std::cout << "{\"packets\":" << packets << ",\"bytes\":" << cache->status()[0] << "}\n";
        return 0;
    }
    auto readAt = [](hongguo::MediaRange& source, int64_t at) {
        require(avio_seek(source.io(), at, SEEK_SET) == at, "seek failed");
        uint8_t bytes[113];
        require(avio_read(source.io(), bytes, sizeof(bytes)) == sizeof(bytes), "short cache read");
        for (size_t i = 0; i < sizeof(bytes); ++i) require(bytes[i] == static_cast<uint8_t>((at + i) % 251), "cache bytes differ");
    };
    if (mode == "cache-priority") {
        std::atomic<bool> backgroundCancelled{false};
        auto background = std::async(std::launch::async, [&] {
            try { hongguo::MediaRange fill(url, "", backgroundCancelled, cache, true); }
            catch (const std::exception&) { require(backgroundCancelled.load(), "background did not yield"); }
        });
        std::string signal;
        std::getline(std::cin, signal);
        auto start = std::chrono::steady_clock::now();
        { hongguo::MediaRange playing(url, "", cancelled, cache); readAt(playing, 0); }
        auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count();
        backgroundCancelled.store(true);
        require(background.wait_for(std::chrono::seconds(2)) == std::future_status::ready, "preempted background stuck");
        background.get();
        require(elapsed < 1800, "foreground blocked behind background");
        std::cout << "{\"foregroundMs\":" << elapsed << "}\n";
        return 0;
    }
    if (mode == "cache-cancel") {
        hongguo::MediaRange::allowBackground(false);
        auto waiting = std::async(std::launch::async, [&] {
            try { hongguo::MediaRange fill(url, "", cancelled, cache, true); return false; }
            catch (const std::exception&) { return cancelled.load(); }
        });
        std::this_thread::sleep_for(std::chrono::milliseconds(100)); cancelled.store(true);
        require(waiting.wait_for(std::chrono::seconds(1)) == std::future_status::ready && waiting.get(), "background cancellation blocked");
        require(cache->status()[0] == 0, "cancelled task wrote bytes");
    } else {
        if (mode == "cache-concurrent") {
            std::atomic<bool> go{false};
            auto run = [&] { while (!go.load()) std::this_thread::yield(); hongguo::MediaRange reader(url, "", cancelled, cache); readAt(reader, 0); };
            auto a = std::async(std::launch::async, run), b = std::async(std::launch::async, run);
            go.store(true); a.get(); b.get();
        }
        {
            hongguo::MediaRange source(url, "", cancelled, cache);
            readAt(source, 0);
            bool rejected = false;
            try { cache->completePath(); } catch (const std::exception&) { rejected = true; }
            require(rejected, "partial cache accepted as complete");
            readAt(source, source.total() - 113);
            readAt(source, 2 * hongguo::MEDIA_BLOCK_SIZE + 17);
            readAt(source, 13);
        }
        if (mode == "cache-budget" || mode == "cache-disk") {
            require(cache->status()[2] == 1, "disk cache failure not isolated");
        } else {
            hongguo::MediaRange fill(url, "", cancelled, cache, true);
            auto complete = fill.completeCache();
            hongguo::MediaRange::allowBackground(false);
            // long: 已完整的缓存整理不依赖后台网络门槛，暂停或临近结尾也必须能够完成。
            auto localOnly = std::async(std::launch::async, [&] {
                hongguo::MediaRange reader(url, "", cancelled, cache, true);
                return reader.completeCache();
            });
            if (localOnly.wait_for(std::chrono::seconds(1)) != std::future_status::ready) {
                cancelled.store(true); throw std::runtime_error("complete cache blocked by background gate");
            }
            require(localOnly.get() == complete, "complete cache changed");
            hongguo::MediaRange::allowBackground(true);
            std::ifstream raw(complete, std::ios::binary);
            std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(raw)), std::istreambuf_iterator<char>());
            for (size_t i = 0; i < bytes.size(); ++i) require(bytes[i] == i % 251, "completed raw bytes differ");
            require(cache->status()[0] == cache->status()[1], "holes remain");
            std::cout << "{\"bytes\":" << bytes.size() << ",\"sha256\":\"" << hash(bytes.data(), bytes.size()) << "\"}\n";
            return 0;
        }
    }
    std::cout << "{\"passed\":true}\n";
    return 0;
}
struct Decode {
    AVCodecContext* codec = nullptr;
    AVFrame* frame = av_frame_alloc();
    ~Decode() { avcodec_free_context(&codec); av_frame_free(&frame); }
    void receive() {
        int result;
        while ((result = avcodec_receive_frame(codec, frame)) >= 0) {
            auto format = static_cast<AVPixelFormat>(frame->format);
            int size = av_image_get_buffer_size(format, frame->width, frame->height, 1);
            check(size);
            std::vector<uint8_t> pixels(size);
            check(av_image_copy_to_buffer(pixels.data(), size, frame->data, frame->linesize, format, frame->width, frame->height, 1));
            std::cout << "{\"framePts\":" << frame->pts << ",\"sha256\":\"" << hash(pixels.data(), pixels.size()) << "\"}\n";
            av_frame_unref(frame);
        }
        if (result != AVERROR(EAGAIN) && result != AVERROR_EOF) check(result);
    }
};
}

int main(int argc, char** argv) {
    try {
        if (argc < 3) throw std::runtime_error("media-probe dump|decode|remux|key|cancel input [output|seekUs] [spadeFile]");
        av_log_set_level(AV_LOG_ERROR);
        std::string mode = argv[1];
        if (mode.rfind("cache-", 0) == 0) return cacheProbe(argc, argv);
        std::string spade;
        if (argc > 4) { std::ifstream file(argv[4]); if (!file) throw std::runtime_error("密钥材料文件不可读"); std::getline(file, spade); }
        if (mode == "key") {
            std::ifstream file(argv[2]); if (!file) throw std::runtime_error("密钥材料文件不可读"); std::getline(file, spade);
            auto key = hongguo::MediaSession::deriveKey(spade);
            std::cout << hash(key.data(), key.size()) << "\n";
            return 0;
        }
        hongguo::MediaSession session;
        // long: 网络阻塞期间从另一线程取消，验证 AVIO 回调确实能打断在途读取。
        struct CancelTimer {
            std::thread thread;
            ~CancelTimer() { if (thread.joinable()) thread.join(); }
        } timer;
        if (mode == "cancel-open" || mode == "cancel-backoff") timer.thread = std::thread([&session, mode] {
            std::this_thread::sleep_for(std::chrono::milliseconds(mode == "cancel-backoff" ? 100 : 200)); session.cancel();
        });
        const char* caFile = std::getenv("HONGGUO_MEDIA_CA_FILE");
        session.open(argv[2], spade, caFile ? caFile : "");
        if (mode == "remux") {
            if (argc < 4) throw std::runtime_error("缺少输出文件");
            std::cout << "{\"packets\":" << session.remux(argv[3]) << "}\n";
            return 0;
        }
        if (mode == "cancel") session.cancel();
        else if (argc > 3 && std::string(argv[3]) != "-") session.seek(std::stoll(argv[3]));
        auto freePacket = [](AVPacket* p) { av_packet_free(&p); };
        std::unique_ptr<AVPacket, decltype(freePacket)> packet(av_packet_alloc(), freePacket);
        if (!packet) throw std::bad_alloc();
        AVFormatContext* format = session.format();
        if (mode == "decode") {
            int index = av_find_best_stream(format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
            check(index);
            auto* stream = format->streams[index];
            const AVCodec* decoder = avcodec_find_decoder(stream->codecpar->codec_id);
            if (!decoder) throw std::runtime_error("解码器未编入原型");
            Decode state;
            state.codec = avcodec_alloc_context3(decoder);
            if (!state.codec || !state.frame) throw std::bad_alloc();
            check(avcodec_parameters_to_context(state.codec, stream->codecpar));
            state.codec->thread_count = 4;
            state.codec->pkt_timebase = stream->time_base;
            check(avcodec_open2(state.codec, decoder, nullptr));
            while (session.read(packet.get())) {
                if (packet->stream_index != index) continue;
                int result = avcodec_send_packet(state.codec, packet.get());
                if (result == AVERROR(EAGAIN)) { state.receive(); result = avcodec_send_packet(state.codec, packet.get()); }
                check(result);
                state.receive();
            }
            check(avcodec_send_packet(state.codec, nullptr));
            state.receive();
            return 0;
        }
        for (unsigned i = 0; i < format->nb_streams; ++i) {
            auto* stream = format->streams[i];
            auto* par = stream->codecpar;
            std::cout << "{\"stream\":" << i << ",\"codec\":\"" << avcodec_get_name(par->codec_id)
                      << "\",\"width\":" << par->width << ",\"height\":" << par->height
                      << ",\"timeBaseNum\":" << stream->time_base.num << ",\"timeBaseDen\":" << stream->time_base.den
                      << ",\"extraSha256\":\"" << hash(par->extradata, par->extradata_size) << "\"}\n";
        }
        while (session.read(packet.get())) {
            auto tb = format->streams[packet->stream_index]->time_base;
            std::cout << "{\"packet\":" << packet->stream_index << ",\"pts\":" << packet->pts
                      << ",\"dts\":" << packet->dts << ",\"duration\":" << packet->duration
                      << ",\"ptsUs\":" << av_rescale_q(packet->pts, tb, AV_TIME_BASE_Q)
                      << ",\"flags\":" << packet->flags << ",\"size\":" << packet->size
                      << ",\"sha256\":\"" << hash(packet->data, packet->size) << "\"}\n";
        }
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "media-probe: " << error.what() << "\n";
        return 1;
    }
}
