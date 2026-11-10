// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
extern "C" {
#include "libavformat/avformat.h"
}

namespace hongguo {
class MediaRange;
class MediaCache;
// long: 当前集和下集各拥有一个会话，只有取消信号可以跨线程，避免 seek/预取共用游标。
class MediaSession {
public:
    MediaSession();
    ~MediaSession();
    MediaSession(const MediaSession&) = delete;
    MediaSession& operator=(const MediaSession&) = delete;
    void open(const std::string& location, const std::string& spade = "", const std::string& caFile = "",
        std::shared_ptr<MediaCache> cache = nullptr, bool background = false);
    std::string completeCache();
    bool read(AVPacket* packet);
    void seek(int64_t timeUs);
    int64_t remux(const std::string& target);
    void cancel() { cancelled_.store(true); }
    AVFormatContext* format() const { return input_; }
    int64_t totalBytes() const;
    static std::array<uint8_t, 16> deriveKey(const std::string& spade);
private:
    static int interrupted(void* opaque);
    void checkCancelled() const;
    AVFormatContext* input_ = nullptr;
    std::atomic<bool> cancelled_{false};
    std::unique_ptr<MediaRange> range_;
    std::shared_ptr<MediaCache> cacheOwner_;
};
}
