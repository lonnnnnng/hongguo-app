// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <atomic>
#include <cstdint>
#include <string>
#include <vector>
#include <memory>
#include "media_cache.h"
extern "C" {
#include "libavformat/avio.h"
}

namespace hongguo {
class MediaRange {
public:
    MediaRange(std::string url, std::string caFile, std::atomic<bool>& cancelled,
        std::shared_ptr<MediaCache> cache = nullptr, bool background = false);
    ~MediaRange();
    MediaRange(const MediaRange&) = delete;
    MediaRange& operator=(const MediaRange&) = delete;
    AVIOContext* io() const { return io_; }
    int64_t total() const { return total_; }
    void throwIfFailed() const;
    std::string completeCache();
    static void allowBackground(bool allowed);
private:
    void fetch(int64_t start);
    void fetchNetwork(int64_t start);
    void fetchAttempt(int64_t start);
    static int interrupted(void* opaque);
    static int read(void* opaque, uint8_t* output, int size);
    static int64_t seek(void* opaque, int64_t position, int whence);
    std::string url_, caFile_, host_, lastError_;
    std::atomic<bool>& cancelled_;
    AVIOContext* io_ = nullptr;
    int64_t deadline_ = 0, position_ = 0, total_ = 0, blockStart_ = 0;
    int received_ = 0;
    const char* stage_ = "open";
    std::vector<uint8_t> block_;
    std::shared_ptr<MediaCache> cache_;
    bool background_ = false, tls_ = false;
    bool yielded_ = false;
};
}
