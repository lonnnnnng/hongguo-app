// SPDX-License-Identifier: GPL-3.0-only
#include "media_cache.h"
#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdio>
#include <fcntl.h>
#include <stdexcept>
#include <unistd.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace hongguo {
MediaCache::MediaCache(std::string path, std::string url, int64_t limit)
    : path_(std::move(path)), url_(std::move(url)), limit_(limit) {
    // long: 调用方创建独占临时文件，原生接管后仅最后一个会话释放时删除，避免取消时边写边删。
    fd_ = ::open(path_.c_str(), O_RDWR | O_TRUNC | O_CLOEXEC, 0600);
    if (fd_ < 0) throw std::runtime_error("无法创建播放分段缓存");
}
MediaCache::~MediaCache() { if (fd_ >= 0) ::close(fd_); ::unlink(path_.c_str()); }
void MediaCache::checkUrl(const std::string& url) const {
    if (url != url_) throw std::runtime_error("分段缓存资源身份不匹配");
}
void MediaCache::disable(const char* reason) {
    failed_ = true;
    ready_.clear();
    bytes_ = 0;
    visibleBytes_.store(0); visibleFailed_.store(true);
    changed_.notify_all();
#ifdef __ANDROID__
    __android_log_print(ANDROID_LOG_WARN, "NativeMediaCache", "event=disabled reason=%s errno=%d", reason, errno);
#else
    std::fprintf(stderr, "NativeMediaCache: event=disabled reason=%s errno=%d\n", reason, errno);
#endif
}
bool MediaCache::acquire(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total, std::atomic<bool>& cancelled) {
    std::unique_lock<std::mutex> lock(mutex_);
    for (;;) {
        if (cancelled.load()) throw std::runtime_error("媒体任务已取消");
        if (total_) total = total_;
        if (failed_) return false;
        if (ready_.count(offset)) return readLocked(offset, bytes, total);
        if (pending_.insert(offset).second) return false;
        // long: 同段只允许一个下载者；等待者取消不撤销其他会话正在提交的有效分段。
        changed_.wait_for(lock, std::chrono::milliseconds(10));
    }
}
bool MediaCache::lookup(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total) {
    std::lock_guard<std::mutex> lock(mutex_);
    return readLocked(offset, bytes, total);
}
bool MediaCache::readLocked(int64_t offset, std::vector<uint8_t>& bytes, int64_t& total) {
    if (total_) total = total_;
    if (failed_ || !ready_.count(offset)) return false;
    bytes.resize(static_cast<size_t>(std::min<int64_t>(MEDIA_BLOCK_SIZE, total_ - offset)));
    size_t at = 0;
    while (at < bytes.size()) {
        auto count = pread(fd_, bytes.data() + at, bytes.size() - at, offset + at);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) { disable("read"); return false; }
        at += count;
    }
    return true;
}
void MediaCache::commit(int64_t offset, const std::vector<uint8_t>& bytes, int64_t total) {
    std::lock_guard<std::mutex> lock(mutex_);
    pending_.erase(offset);
    changed_.notify_all();
    if (failed_) return;
    if ((total_ && total_ != total) || total <= 0 || total > limit_ || offset % MEDIA_BLOCK_SIZE ||
        offset >= total || bytes.size() != static_cast<size_t>(std::min<int64_t>(MEDIA_BLOCK_SIZE, total - offset))) {
        disable("size_or_budget"); return;
    }
    if (!total_) {
        total_ = total;
        visibleTotal_.store(total);
        // long: 文件长度用于容量预算，完整性只由已提交区间判断，稀疏洞绝不能当已下载字节。
        if (ftruncate(fd_, total) != 0) { disable("allocate"); return; }
    }
    size_t at = 0;
    while (at < bytes.size()) {
        auto count = pwrite(fd_, bytes.data() + at, bytes.size() - at, offset + at);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) { disable("write"); return; }
        at += count;
    }
    if (ready_.insert(offset).second) bytes_ += bytes.size();
    visibleBytes_.store(bytes_);
}
void MediaCache::release(int64_t offset) {
    std::lock_guard<std::mutex> lock(mutex_);
    pending_.erase(offset); changed_.notify_all();
}
std::vector<int64_t> MediaCache::status() {
    // long: UI 只读原子统计，不等待磁盘写入锁，慢存储不能卡住播放界面。
    return {visibleBytes_.load(), visibleTotal_.load(), visibleFailed_.load() ? 1 : 0};
}
std::string MediaCache::completePath() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (failed_ || !total_ || bytes_ != total_ || !pending_.empty()) throw std::runtime_error("播放分段尚未完整");
    if (fsync(fd_) != 0) { disable("sync"); throw std::runtime_error("播放分段刷盘失败"); }
    return path_;
}
}
