// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <set>
#include <string>
#include <vector>

namespace hongguo {
constexpr int MEDIA_BLOCK_SIZE = 512 * 1024;

// long: 分段索引只属于一次播放资源，seek 重开会话复用；进程退出后残片不能冒充可恢复成品。
class MediaCache {
public:
    MediaCache(std::string path, std::string url, int64_t limit);
    ~MediaCache();
    bool acquire(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total, std::atomic<bool>& cancelled);
    bool lookup(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total);
    void commit(int64_t offset, const std::vector<uint8_t>& bytes, int64_t total);
    void release(int64_t offset);
    void checkUrl(const std::string& url) const;
    std::vector<int64_t> status();
    std::string completePath();
private:
    bool readLocked(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total);
    void disable(const char* reason);
    std::string path_, url_;
    int fd_ = -1;
    int64_t limit_, total_ = 0, bytes_ = 0;
    bool failed_ = false;
    std::atomic<int64_t> visibleTotal_{0}, visibleBytes_{0};
    std::atomic<bool> visibleFailed_{false};
    std::set<int64_t> ready_, pending_;
    std::mutex mutex_;
    std::condition_variable changed_;
};
}
