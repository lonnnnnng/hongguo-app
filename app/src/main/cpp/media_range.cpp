// SPDX-License-Identifier: GPL-3.0-only
#include "media_range.h"
#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cstring>
#include <cstdio>
#include <limits>
#include <map>
#include <netdb.h>
#include <sstream>
#include <stdexcept>
#include <mutex>
#include <deque>
#include <functional>
#include <mbedtls/error.h>
#include <mbedtls/net_sockets.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif
extern "C" {
#include "libavformat/avformat.h"
#include "libavutil/mem.h"
#include "libavutil/opt.h"
#include "libavutil/time.h"
}

namespace {
struct NetworkEvidence {
    int http = 0, tls = 0, transport = 0, dns = 0;
    unsigned verify = 0;
    const char* tlsStage = "none";
    bool cleanup = false;
};
thread_local NetworkEvidence* currentEvidence = nullptr;
struct EvidenceScope {
    NetworkEvidence* previous;
    explicit EvidenceScope(NetworkEvidence& evidence) : previous(currentEvidence) { currentEvidence = &evidence; }
    ~EvidenceScope() { currentEvidence = previous; }
};
}

// long: libavformat 会在错误返回前销毁 HTTP/TLS 上下文，按当前 IO 线程保留结构化证据，避免并发预取串线。
extern "C" void ff_hongguo_network_event(const char* stage, int code, unsigned flags) {
    if (!currentEvidence) return;
    auto& e = *currentEvidence;
    if (!std::strcmp(stage, "tls_cleanup")) { e.cleanup = true; return; }
    if (e.cleanup) return;
    if (!std::strcmp(stage, "http_status")) e.http = code;
    else if (!std::strcmp(stage, "dns")) e.dns = code;
    else if (!std::strncmp(stage, "tcp_", 4) || !std::strncmp(stage, "tls_transport_", 14)) {
        // long: buffered IO 可能先读到 reset，随后又得到 EOF，后者不能覆盖触发失败的原始原因。
        if (!e.transport || e.transport == AVERROR(EAGAIN) || e.transport == AVERROR_EOF) e.transport = code;
    }
    else { e.tls = code; e.tlsStage = stage; e.verify |= flags; }
}

namespace hongguo {
namespace {
constexpr int BLOCK_SIZE = MEDIA_BLOCK_SIZE;
constexpr int MAX_ATTEMPTS = 3;
std::atomic<uint64_t> nextRequest{1};
std::atomic<int> foregroundReads{0};
std::atomic<bool> backgroundAllowed{true};
std::mutex backgroundLock;
std::deque<uint64_t> backgroundQueue;
uint64_t nextBackground = 1;
bool backgroundBusy = false;
struct YieldToPlayback : std::exception {};
struct ForegroundRead {
    bool active;
    explicit ForegroundRead(bool active) : active(active) { if (active) ++foregroundReads; }
    ~ForegroundRead() { if (active) --foregroundReads; }
};
bool backgroundMayRun() { return backgroundAllowed.load() && foregroundReads.load() == 0; }
struct BackgroundTurn {
    uint64_t ticket = 0;
    bool acquired = false;
    explicit BackgroundTurn(bool background) {
        if (background) {
            std::lock_guard<std::mutex> lock(backgroundLock);
            ticket = nextBackground++; backgroundQueue.push_back(ticket);
        }
    }
    bool wait(std::atomic<bool>& cancelled, const std::function<bool()>& cached) {
        if (!ticket) return true;
        for (;;) {
            if (cancelled.load()) throw std::runtime_error("媒体任务已取消");
            if (cached()) return false;
            {
                std::lock_guard<std::mutex> lock(backgroundLock);
                if (!backgroundBusy && backgroundMayRun() && backgroundQueue.front() == ticket) {
                    backgroundQueue.pop_front(); backgroundBusy = acquired = true; return true;
                }
            }
            av_usleep(10000);
        }
    }
    ~BackgroundTurn() {
        if (!ticket) return;
        std::lock_guard<std::mutex> lock(backgroundLock);
        if (acquired) backgroundBusy = false;
        else backgroundQueue.erase(std::remove(backgroundQueue.begin(), backgroundQueue.end(), ticket), backgroundQueue.end());
    }
};
struct IoFailure : std::runtime_error {
    int code;
    explicit IoFailure(int code) : std::runtime_error("视频网络读取失败"), code(code) { }
};
bool transientSocket(int code) {
    return code == AVERROR(ETIMEDOUT) || code == AVERROR(ECONNRESET) || code == AVERROR(ECONNREFUSED) ||
        code == AVERROR(ECONNABORTED) || code == AVERROR(EPIPE) || code == AVERROR(ENETUNREACH) ||
        code == AVERROR(EHOSTUNREACH) || code == AVERROR(ENETDOWN);
}
bool mayRetry(int code, const NetworkEvidence& e) {
    // long: 证书、主机名、TLS 协议/配置及不明确的 EIO 均不重试；只接受已识别的传输故障。
    if (e.verify || (e.tls && std::strcmp(e.tlsStage, "tls_handshake") &&
        std::strcmp(e.tlsStage, "mbedtls_ssl_read") && std::strcmp(e.tlsStage, "mbedtls_ssl_write"))) return false;
    if (e.tls && (e.tls != MBEDTLS_ERR_NET_CONN_RESET && e.tls != MBEDTLS_ERR_NET_SEND_FAILED &&
                  e.tls != MBEDTLS_ERR_NET_RECV_FAILED)) return false;
    if (e.tls && !transientSocket(e.transport)) return false;
    if (e.http && e.http != 206)
        return e.http == 408 || e.http == 500 || e.http == 502 || e.http == 503 || e.http == 504;
    if (e.dns) return e.dns == EAI_AGAIN;
    return transientSocket(code) || transientSocket(e.transport);
}
void diagnostic(const std::string& line) {
#ifdef __ANDROID__
    __android_log_write(ANDROID_LOG_INFO, "NativeMediaNetwork", line.c_str());
#else
    std::fprintf(stderr, "NativeMediaNetwork: %s\n", line.c_str());
#endif
}
struct Request {
    AVIOContext* io = nullptr;
    AVDictionary* options = nullptr;
    uint8_t* headers = nullptr;
    ~Request() { avio_closep(&io); av_dict_free(&options); av_free(headers); }
    void set(const char* name, const std::string& value) {
        if (av_dict_set(&options, name, value.c_str(), 0) < 0) throw std::bad_alloc();
    }
};
int64_t number(const std::string& value) {
    if (value.empty() || !std::all_of(value.begin(), value.end(), [](unsigned char c) { return c >= '0' && c <= '9'; }))
        throw std::runtime_error("视频分段数值格式异常");
    size_t consumed = 0;
    auto result = std::stoll(value, &consumed);
    if (consumed != value.size()) throw std::runtime_error("视频分段数值格式异常");
    return result;
}
std::string trim(std::string value) {
    auto first = value.find_first_not_of(" \t\r");
    if (first == std::string::npos) return "";
    return value.substr(first, value.find_last_not_of(" \t\r") - first + 1);
}
}

MediaRange::MediaRange(std::string url, std::string caFile, std::atomic<bool>& cancelled,
    std::shared_ptr<MediaCache> cache, bool background)
    : url_(std::move(url)), caFile_(std::move(caFile)), cancelled_(cancelled), cache_(std::move(cache)), background_(background) {
    if (url_.size() > 16000 || url_.find_first_of("\r\n\t ") != std::string::npos) throw std::runtime_error("媒体地址无效");
    char protocol[16]{}, auth[256]{}, host[1024]{};
    int port = -1;
    av_url_split(protocol, sizeof(protocol), auth, sizeof(auth), host, sizeof(host), &port, nullptr, 0, url_.c_str());
    bool tls = std::string(protocol) == "https";
    bool local = std::string(protocol) == "http" && (std::string(host) == "127.0.0.1" || std::string(host) == "localhost" || std::string(host) == "::1");
    if ((!tls && !local) || !host[0] || auth[0] || (tls && caFile_.empty())) throw std::runtime_error("媒体地址或 TLS 信任配置无效");
    tls_ = tls;
    host_ = host;
    if (cache_) cache_->checkUrl(url_);
    // long: 首次有界读取确认总长，后续 AVIO seek 仅改游标，在需要样本时才发 Range。
    fetch(0);
    auto* buffer = static_cast<uint8_t*>(av_malloc(32768));
    if (!buffer) throw std::bad_alloc();
    io_ = avio_alloc_context(buffer, 32768, 0, this, read, nullptr, seek);
    if (!io_) { av_free(buffer); throw std::bad_alloc(); }
    io_->seekable = AVIO_SEEKABLE_NORMAL;
}
MediaRange::~MediaRange() { if (io_) { av_freep(&io_->buffer); avio_context_free(&io_); } }
int MediaRange::interrupted(void* opaque) {
    auto* self = static_cast<MediaRange*>(opaque);
    if (self->background_ && !backgroundMayRun()) self->yielded_ = true;
    return self->cancelled_.load() || self->yielded_ ||
        (self->deadline_ && av_gettime_relative() >= self->deadline_);
}

void MediaRange::fetch(int64_t start) {
    // long: 固定边界让索引探测、seek 和补洞命中同一分段，避免重叠 Range 再次下载。
    if (cache_) start = start / BLOCK_SIZE * BLOCK_SIZE;
    // long: 本地命中不竞争网络配额，即使暂停后台下载，也能完成读盘和整理已收齐的缓存。
    if (cache_ && cache_->lookup(start, block_, total_)) { blockStart_ = start; lastError_.clear(); return; }
    ForegroundRead foreground(!background_);
    for (;;) {
        if (cancelled_.load()) throw std::runtime_error("媒体任务已取消");
        if (background_ && cache_ && cache_->status()[2]) throw std::runtime_error("播放分段缓存已停用");
        // long: 两个后台任务按分段 FIFO 轮转，补洞与下集预取都能推进；前台仍可随时抢占。
        BackgroundTurn background(background_);
        if (!background.wait(cancelled_, [&] { return cache_ && cache_->lookup(start, block_, total_); })) {
            blockStart_ = start; lastError_.clear(); return;
        }
        if (cache_ && cache_->acquire(start, block_, total_, cancelled_)) {
            blockStart_ = start; lastError_.clear(); return;
        }
        try {
            fetchNetwork(start);
            if (cache_) cache_->commit(start, block_, total_);
            return;
        } catch (const YieldToPlayback&) {
            // long: 前台缺段或进入缓冲即打断低优先级请求；半段从未提交，因此不会污染缓存。
            if (cache_) cache_->release(start);
            diagnostic("event=yield host=" + host_ + " offset=" + std::to_string(start));
            deadline_ = 0; lastError_.clear();
        } catch (...) { if (cache_) cache_->release(start); throw; }
    }
}

void MediaRange::allowBackground(bool allowed) { backgroundAllowed.store(allowed); }
std::string MediaRange::completeCache() {
    if (!cache_) throw std::runtime_error("播放分段缓存未启用");
    for (int64_t offset = 0; offset < total_; offset += BLOCK_SIZE) {
        if (cache_->status()[2]) throw std::runtime_error("播放分段缓存写入失败或超过预算");
        fetch(offset);
    }
    return cache_->completePath();
}

void MediaRange::fetchNetwork(int64_t start) {
    yielded_ = false;
    const auto requestId = nextRequest.fetch_add(1);
    const int64_t began = av_gettime_relative();
    lastError_.clear();
    // long: 重试只重取尚未提交的整个分段，共用三十秒预算，不重开 demux 或回放已经提交的样本。
    deadline_ = began + 30 * 1000000LL;
    for (int attempt = 1; attempt <= MAX_ATTEMPTS; ++attempt) {
        NetworkEvidence evidence;
        EvidenceScope scope(evidence);
        received_ = 0;
        stage_ = "open";
        try {
            if (interrupted(this)) throw IoFailure(AVERROR_EXIT);
            fetchAttempt(start);
            if (attempt > 1) diagnostic("event=recovered request=" + std::to_string(requestId) + " host=" + host_ +
                " offset=" + std::to_string(start) + " attempt=" + std::to_string(attempt));
            deadline_ = 0;
            return;
        } catch (const std::exception& error) {
            if (background_ && !cancelled_.load() && (yielded_ || !backgroundMayRun())) throw YieldToPlayback();
            const auto* io = dynamic_cast<const IoFailure*>(&error);
            int code = io ? io->code : AVERROR_INVALIDDATA;
            bool cancelled = cancelled_.load();
            bool expired = av_gettime_relative() >= deadline_;
            if (cancelled) { stage_ = "cancel"; code = AVERROR_EXIT; }
            else if (expired) { stage_ = "deadline"; code = AVERROR(ETIMEDOUT); }
            const int delayMs = attempt == 1 ? 200 : 500;
            bool retry = io && !cancelled && !expired && attempt < MAX_ATTEMPTS && mayRetry(code, evidence)
                && av_gettime_relative() + delayMs * 1000LL < deadline_;
            char nativeText[AV_ERROR_MAX_STRING_SIZE]{};
            char tlsText[192]{};
            av_strerror(code, nativeText, sizeof(nativeText));
            if (evidence.tls) mbedtls_strerror(evidence.tls, tlsText, sizeof(tlsText));
            std::ostringstream details;
            details << "request=" << requestId << " host=" << host_ << " offset=" << start
                << " requested=" << (total_ ? std::min<int64_t>(BLOCK_SIZE, total_ - start) : BLOCK_SIZE)
                << " received=" << received_ << " attempt=" << attempt << "/" << MAX_ATTEMPTS
                << " stage=" << stage_ << " nativeCode=" << code << " nativeText=\"" << nativeText
                << "\" httpStatus=" << evidence.http << " transportCode=" << evidence.transport
                << " dnsCode=" << evidence.dns << " tlsStage=" << evidence.tlsStage
                << " tlsCode=" << evidence.tls << " tlsText=\"" << tlsText << "\" verifyFlags=" << evidence.verify
                << " elapsedMs=" << (av_gettime_relative() - began) / 1000
                << " retry=" << (retry ? "true" : "false") << " delayMs=" << (retry ? delayMs : 0);
            lastError_ = std::string(error.what()) + " [" + details.str() + "]";
            diagnostic("event=failure " + details.str() + " reason=" + error.what());
            if (!retry) throw std::runtime_error(lastError_);
            const int64_t resume = av_gettime_relative() + delayMs * 1000LL;
            while (av_gettime_relative() < resume) {
                if (interrupted(this)) {
                    if (background_ && !cancelled_.load() && (yielded_ || !backgroundMayRun())) throw YieldToPlayback();
                    lastError_ = cancelled_.load() ? "媒体任务已取消（重试退避中）" : "视频分段整体截止（重试退避中）";
                    diagnostic("event=retry_aborted request=" + std::to_string(requestId) + " stage=backoff");
                    throw std::runtime_error(lastError_);
                }
                av_usleep(10000);
            }
        }
    }
}

void MediaRange::fetchAttempt(int64_t start) {
    if (cancelled_.load()) throw std::runtime_error("媒体任务已取消");
    const int64_t requestedEnd = total_ ? std::min(start + BLOCK_SIZE, total_) : start + BLOCK_SIZE;
    Request request;
    // long: CDN Range 源会迁移到签名地址；HTTPS 请求只允许继续走 HTTPS，且最多跳转五次。
    request.set("protocol_whitelist", tls_ ? "https,tcp,tls" : "http,tcp");
    request.set("max_redirects", tls_ ? "5" : "0");
    request.set("reconnect", "0");
    request.set("multiple_requests", "0");
    request.set("seekable", "1");
    request.set("offset", std::to_string(start));
    request.set("end_offset", std::to_string(requestedEnd));
    request.set("headers", "Accept-Encoding: identity\r\n");
    request.set("referer", "https://novel.snssdk.com/");
    request.set("icy", "0");
    request.set("rw_timeout", "15000000");
    request.set("tls_verify", "1");
    if (!caFile_.empty()) request.set("ca_file", caFile_);
    AVIOInterruptCB callback{interrupted, this};
    int opened = avio_open2(&request.io, url_.c_str(), AVIO_FLAG_READ, &callback, &request.options);
    if (opened < 0) throw IoFailure(opened);
    stage_ = "headers";
    if (av_opt_get(request.io, "hongguo_response_headers", AV_OPT_SEARCH_CHILDREN, &request.headers) < 0 || !request.headers)
        throw std::runtime_error("视频分段响应头不可用");
    std::istringstream input(reinterpret_cast<char*>(request.headers));
    std::string line;
    std::getline(input, line);
    std::istringstream status(line);
    std::string version;
    int code = 0;
    status >> version >> code;
    if (version.rfind("HTTP/", 0) != 0 || code != 206) throw std::runtime_error("视频分段要求 HTTP 206");
    std::map<std::string, std::string> headers;
    while (std::getline(input, line) && !trim(line).empty()) {
        auto colon = line.find(':');
        if (colon == std::string::npos) throw std::runtime_error("视频分段响应头无效");
        auto name = line.substr(0, colon);
        std::transform(name.begin(), name.end(), name.begin(), [](unsigned char c) { return std::tolower(c); });
        if (name != "content-range" && name != "content-length" && name != "content-encoding") continue;
        if (!headers.emplace(name, trim(line.substr(colon + 1))).second) throw std::runtime_error("视频分段响应头重复");
    }
    const auto range = headers["content-range"];
    auto dash = range.find('-', 6), slash = range.find('/', 6);
    if (range.rfind("bytes ", 0) != 0 || dash == std::string::npos || slash <= dash || slash == std::string::npos)
        throw std::runtime_error("视频分段范围格式无效");
    int64_t begin = number(range.substr(6, dash - 6));
    int64_t end = number(range.substr(dash + 1, slash - dash - 1));
    int64_t total = number(range.substr(slash + 1));
    if (total <= 0 || total > std::numeric_limits<int64_t>::max() - BLOCK_SIZE || begin != start || start >= total || end != std::min(requestedEnd, total) - 1 || (total_ && total_ != total))
        throw std::runtime_error("视频分段范围或总长不匹配");
    int size = static_cast<int>(end - start + 1);
    if (headers.count("content-length") && number(headers["content-length"]) != size) throw std::runtime_error("视频分段声明长度不匹配");
    std::string encoding = headers["content-encoding"];
    std::transform(encoding.begin(), encoding.end(), encoding.begin(), [](unsigned char c) { return std::tolower(c); });
    if (!encoding.empty() && encoding != "identity") throw std::runtime_error("视频分段编码不支持");
    // long: 首次响应体断连后重试也必须保持已确认总长，不能拼接变更后的资源。
    total_ = total;
    stage_ = "body";
    std::vector<uint8_t> bytes(size);
    int at = 0;
    while (at < size) {
        if (interrupted(this)) throw IoFailure(AVERROR_EXIT);
        int count = avio_read(request.io, bytes.data() + at, size - at);
        if (count < 0) throw IoFailure(count);
        if (count == 0) throw std::runtime_error("视频分段截断");
        at += count;
        received_ = at;
    }
    stage_ = "end";
    uint8_t extra;
    if (avio_read(request.io, &extra, 1) != AVERROR_EOF) throw std::runtime_error("视频分段结尾异常");
    if (interrupted(this)) throw IoFailure(AVERROR_EXIT);
    total_ = total;
    blockStart_ = start;
    block_ = std::move(bytes);
    lastError_.clear();
}

void MediaRange::throwIfFailed() const { if (!lastError_.empty()) throw std::runtime_error(lastError_); }

int MediaRange::read(void* opaque, uint8_t* output, int size) {
    auto* self = static_cast<MediaRange*>(opaque);
    if (self->cancelled_.load()) return AVERROR_EXIT;
    if (self->position_ >= self->total_) return AVERROR_EOF;
    try {
        if (self->position_ < self->blockStart_ || self->position_ >= self->blockStart_ + static_cast<int64_t>(self->block_.size())) self->fetch(self->position_);
        int offset = static_cast<int>(self->position_ - self->blockStart_);
        int count = std::min(size, static_cast<int>(self->block_.size()) - offset);
        std::memcpy(output, self->block_.data() + offset, count);
        self->position_ += count;
        return count;
    } catch (const std::exception& error) {
        self->lastError_ = error.what();
        return self->cancelled_.load() ? AVERROR_EXIT : AVERROR(EIO);
    }
}
int64_t MediaRange::seek(void* opaque, int64_t position, int whence) {
    auto* self = static_cast<MediaRange*>(opaque);
    if (self->cancelled_.load()) return AVERROR_EXIT;
    if (whence == AVSEEK_SIZE) return self->total_;
    whence &= ~AVSEEK_FORCE;
    int64_t base = whence == SEEK_SET ? 0 : whence == SEEK_CUR ? self->position_ : whence == SEEK_END ? self->total_ : -1;
    if (base < 0 || position < -base || position > self->total_ - base) return AVERROR(EINVAL);
    return self->position_ = base + position;
}
}
