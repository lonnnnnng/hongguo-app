# librempeg 媒体网络与解密迁移

作者：long。更新：2026-11-10（北京时间）。

## 范围与切换条件

迁移媒体 CDN 的 HTTP(S)/Range、seek、spade_a 内容密钥派生、MP4/CENC 解密和下集明文 MP4 生成。新版 API、profile、请求签名、Media3 播放控制、HEVC 硬解、BVC2 Renderer、缓存 LRU 和 UI 仍由原模块维护。

当前集保持在线起播，同时复用下载分段缓存本集；下集保持首帧后预取、完整解密、fsync、取消锁内原子发布。原型通过不等于生产切换完成；原 Kotlin 链路保留到 Android 首帧、随机 seek、软硬解切换、预取及自动切集全部通过。最终阶段再删除生产中的旧 Range/CENC 实现。

## 当前实现状态

v0.1.41 已接入 JNI、Media3 在线样本桥、当前集分段缓存和原生完整预取，并重建同一个 `libhongguo_bvc2.so`。编译属性 `hongguoNativeMedia` 默认 `true`；验收阶段可用 `-PhongguoNativeMedia=false` 编译旧 Kotlin 链路作对照，没有运行时静默回退。旧实现须等 App 播放验收通过后移除。

- `app/src/main/cpp/media_session.{h,cpp}`：原生 spade_a 派生；MOV demuxer 使用 `decryption_key`；输出明文 AVPacket；按时间 seek；按原编码转封装为 MP4。
- `app/src/main/cpp/media_range.{h,cpp}`：通过 libavformat HTTP/TLS 协议实现 512 KiB 有界读取，严格校验 HTTP 206、Content-Range、可选 Content-Length、稳定总长和 identity 编码。每次请求 30 秒截止，读取超时 15 秒；禁止重定向；取消通过 AVIO interrupt callback 打断。
- 自定义 AVIO 将原生 Range 字节交给 MOV；只有解复用/解密后的 packet 才交给未来的 Media3 桥，不能将 packet 当原始 MP4 字节。
- `tools/native/patches/librempeg-bvc2-mp4.patch`：给 MP4 muxer 增加 bvc2 tag；读取并原样写出 bv2C；BVC2 decoder 继续从样本内读取参数集，避免把不透明 bv2C 当作标准 VVC 初始化 NAL。
- `tools/native/patches/librempeg-http-headers.patch`：有界导出实际响应头供调用层校验。没有改变默认请求或 TLS 校验策略。
- `tools/native/patches/librempeg-network-diagnostics.patch`：在 HTTP 状态解析、DNS/TCP 和 TLS 失败点报告结构化错误；用当前 IO 线程绑定请求证据，保留第一个有效传输错误，不让 EOF 或关闭连接覆盖它。该补丁不放宽证书验证。
- `tools/native/build_tls.py`：固定 Mbed TLS 3.6.7 官方源码及 SHA-256，构建静态 TLS 库。原型没有引入 FFmpegKit 或命令行程序到 APK。
- `tools/native/build_media_probe.py`：在 `app/build/media-probe/<patch hash>/` 隔离应用补丁和编译；固定 librempeg `e375cbb14fc3ba0ce86703465b441b891270d599`，保留原上游检出。普通原型模式不触碰 APK 库；`build_bvc2.py` 调用 `--library` 才重建随包库并更新哈希清单。
- `app/src/main/cpp/media_jni.cpp` / `LibrempegSession.java`：句柄注册表使用 shared_ptr，操作加锁，取消不等待操作锁；当前线程中断通过短周期监听转换为 native 取消。底层不会向 Java 返回裸指针。
- `LibrempegMedia.kt`：实现 Media3 1.4.1 `ProgressiveMediaExtractor`，向 TrackOutput 输出 Format/样本/PTS/关键帧。复用 ProgressiveMediaPeriod 的缓冲背压，AVC/HEVC 转 Annex B，BVC2 原样提交。DataSpec 使用逻辑位置，实际 Range 偏移由 AVIO 管理；seek 重新打开会话后按时间定位。native 读包错误不按逻辑位置自动重试，防止重复或遗漏样本。
- `MediaTrustRoots.kt`：默认 X509TrustManager 提供 App 信任根，导出带内容哈希的私有 PEM 快照；native 保持 TLS 证书链及主机名验证。每次新播放/预取任务检查系统根，旧会话使用自己的快照路径。
- `PlayerActivity.kt`：当前集走在线样本桥并共享分段缓存；下集走 JNI remux、关闭、fsync，再由原有 CacheDownload 发布；缓存命中仍使用已验证的项目 MP4 Extractor。

### 当前集边播边缓存（v0.1.41，2026-11-10）

`media_cache.{h,cpp}` 将已验证的原始 Range 按 512 KiB 对齐写入独占 `.range.*.tmp`。它保存已提交区间与正在下载的区间，同段的并发读取等待已有请求，seek 重建 demux 会话仍使用同一缓存拥有者。缓存绑定当前完整 URL，只在这一代播放中复用，避免跨资源或签名刷新后拼接旧分段。

`LibrempegSession.RangeCache` 持有原生共享对象；`LibrempegMedia` 的短命读取会话引用它。`CurrentEpisodeCache` 在首帧后启动独立补洞会话，复用已下载区间，只请求缺口。区间全覆盖、原始文件 fsync 后，用新的本地 `MediaSession` 解密转封装；最终明文 MP4 仍经 `CacheDownload.write`、fsync 和取消锁内原子发布。在线读取、补洞与本地转封装不共用 demux 游标，也不重新编码。

- 本集缓存不依赖“预取下一集”开关，首集、跳播集也能缓存。UI 第一行显示本集缓存进度、整理中或已缓存，第二行仍显示下集状态。
- 网络优先级：首帧前、缓冲或退到后台暂停后台网络；前台恢复至少 5 秒缓冲才放行，低于 2 秒再次暂停。前台暂停播放及自然结束时可继续补洞。当前集补洞与下集预取按分段 FIFO 轮转；前台缺段请求会打断在途后台请求。被打断的半段不提交，已完成的段不会重复请求。让路日志为 `NativeMediaNetwork event=yield`，不计作网络故障。
- 本地命中不受后台网络门槛限制，已经收齐的资源仍能整理成品。每个实际 Range 请求保留 30 秒截止及原有有限重试；可暂停的原生后台任务不使用整集墙钟超时，离开本次播放仍立即取消。
- 选中正在预取的下集仍等待其完成；等待期间放行后台任务，避免“等首帧才下载、等下载才首帧”的互等。
- 磁盘写入/读取失败或资源超过缓存预算时停用分段缓存，当前播放继续从网络读取。补洞或转封装失败仅记录 `PlaybackCache event=failed`，不能触发播放器错误。
- 进度按已提交区间字节统计。稀疏文件的长度只参与容量预算，不能作为完整性证据。临时文件的创建和保护共用 LRU 锁，防止清理线程删除刚创建的文件。
- `.mp4` 和 `.tmp` 共用容量统计、LRU 与清理；CA 等辅助文件不计入。单个原始资源最多为配置容量的一半，给转封装留出空间。沿用现有规则：正在播放/写入的保护文件不淘汰，因此转换和下集预取并存时可能暂时超过上限，后续 LRU 清理再回收已解除保护的旧文件。
- 切集/退出取消本集补洞，最后一个原生引用退出后删除原始临时文件；完整 MP4 保留供回看。本版不做跨进程残片续传，进程异常退出留下的 `.tmp` 由同一 LRU/手动清理回收，不能作为完整缓存命中。

验证入口：`tools/native/test_media_cache.py`。覆盖随机读取/重开/同段并发去重、缺口拒绝、后台取消、真实文件系统写入失败、容量停用、前台抢占、后台暂停后的完整本地读取，以及 47/48/49 的 HEVC/BVC2/CENC 逐包/逐帧对照。`tools/native/MediaCacheProbe.java` 用手机本地 HTTP 服务器检验 APK 内 JNI 的 seek、缺口补齐、请求次数和离线成品摘要；这不替代用户操作 App 的首帧及界面验收。

本轮结果：9 项主机缓存测试、32 项网络/TLS 故障测试、91 项 JVM 单测、Debug/Release Lint 与 APK 构建通过。POCO F2 Pro（31936bb6）的 JNI 检验通过：47/48/49 集分别 27/16/26 次唯一分段请求，补齐后的成品逐包摘要与 Kotlin 明文基线一致。设备安装包已回读核对，SHA-256 为 `91e3f7134acfe00410ac8eb14b532abffff9ba4379ec9efc4da31a5c74602689`；原生库为 `050c4fc58db361800e4d84639c0bef58ffd20de4ede658187be44931c42978f3`。报告保存在忽略目录 `app/build/media-probe/current-cache-report.json`、`current-cache-network-report.json`、`current-cache-device/`。首次独立 JNI 测试遗漏 APK 类路径，因缺 Media3 类而中止；补上 APK 类路径后通过，未放宽 TLS 或设备安全配置。App 本集缓存进度、回看本地命中和下集共存尚待用户界面验收。

### 原型生命周期

每个会话由单一 loader/预取线程操作；只有取消标记可跨线程访问。当前集与下集不能共用同一个 demux 游标。读取失败不能作为正常 EOF；取消后不得继续输出缓存成功。原生转封装只写调用方提供的临时文件，最终 fsync 与原子发布仍交给 `CacheDownload.write()`。

取消终止当前 native 会话。Media3 新一次加载重新打开会话，seek 使用播放器的目标时间定位。关闭句柄后，在途 JNI 调用通过 shared_ptr 持有对象，退出调用后才销毁；父任务退出不能提前删除 native 正在写入的 tmp。JNI 读取、seek、remux 由同一操作锁串行执行，取消只置原子标记。

### 网络错误诊断与有限重试

POCO 验收日志出现过一次第 47 集 `Source error`：播放模型已成功返回，首个媒体连接约 180 ms 失败，再次点击后成功。旧代码丢弃了原生返回码，不能事后将该次失败确定为 CDN、网络或证书问题。

修复后 `NativeMediaNetwork` 在 Release 也记录请求编号、CDN 主机、分段偏移、预期/已读字节、尝试次数、阶段、原生错误码及说明、HTTP 状态、TCP/DNS/TLS 错误、证书 flags、累计耗时、是否重试和恢复结果。不记录完整签名 URL 或内容密钥。错误经 AVIO 的 C 回调、MOV demuxer 和 JNI 上抛时仍保留原始详情。

每个尚未提交的 Range 最多请求 3 次（最多重试 2 次），退避为 200/500 ms，全部尝试和等待共用 30 秒截止。重试完整分段并重新校验响应，保留已确认的总长度；成功前不交付任何该段字节，因此不会重复提交解密样本或从头重放媒体。退避每 10 ms 检查取消。

- 可重试：明确的 socket 超时、连接重置/拒绝/中止、broken pipe、网络/主机暂不可达，临时 DNS `EAI_AGAIN`，HTTP 408/500/502/503/504。
- TLS 错误只有同时具有明确的底层 socket 故障且属于对应 transport error 才可重试。
- 不重试：证书链/主机名验证、CA 文件、其它 TLS 协议/配置错误，403/429 和其它未列入状态，Range/长度/编码不合法，普通 EOF/无原始传输证据的截断，取消及总截止。仍禁止重定向，`tls_verify=1` 不变。

2026-11-10 验证：主机 32 项网络故障/TLS 检查通过，含 HTTPS handshake reset、响应体 reset、临时及持续 5xx、证书和主机名不匹配拒绝、后续 Range 错误详情传播、取消及实际 30 秒截止。合成 CENC 解密与明文转封装回归通过。POCO 本机 7 项故障测试通过：连接建立/响应体 TCP reset 恢复后包摘要一致、两次 503 后恢复、持续 503 恰好 3 次、403/普通截断不重试、退避取消只发 1 次。ADB reverse 会把 RST 转为 EOF，因此这部分使用手机本机 ServerSocket 验证，工具为 `tools/native/MediaNetworkFaultProbe.java`。

报告位于忽略目录 `app/build/media-probe/network-retry-report.json` 与 `app/build/media-probe/poco-retry/device-fault-report.jsonl`；Android 原生库 SHA-256 为 `3632dd14646056e3ec71efbc21037d2f80c9f1746926daeb0d93916fbfee3430`。90 项单测、Debug/Release Lint 和 APK 构建通过。

## 已取得的证据

主机原型与 Android JNI 测试分别记录；JNI 成功不能代替 App 首帧及自动切集验收。

| 验证 | 结果 |
| --- | --- |
| spade_a 固定向量及非法材料拒绝 | 通过；只输出派生密钥的摘要。 |
| 独立 FFmpeg 生成的 HEVC/CENC 文件 | 解密 packet 与原始明文一致，缺密钥拒绝，明文转封装一致。 |
| 第 48 集明文 BVC2 转封装 | 3108 个音视频包、1807 帧的时间戳及 SHA-256 与原文件一致。 |
| 第 49 集明文 BVC2 转封装 | 3601 个音视频包、2094 帧的时间戳及 SHA-256 与原文件一致。 |
| 上述 BVC2 的四个 seek 点 | 1、17.3、42.1、3.7 秒，定位后每轨 packet 是完整时间轴的连续后缀，起点不晚于目标。 |
| 原生 HTTPS + 真实 CENC CDN | 47/48/49 集全部包与当前 Kotlin 解密一致，包数为 2893/3108/3601。 |
| 真实加密资源解密后转封装、逐帧和 seek | 47/48/49 集分别 1682/1807/2094 帧，全部图像哈希与 Kotlin 明文基线一致；各四个 seek 点通过。 |
| 网络失败分支与 TLS | 17 项通过：尾部 moov 跨 Range、seek、错误状态/范围/长度/编码/重复头/截断/总长变化/多余字节拒绝，无重定向；可信证书成功，错误主机名、缺失 CA、不可信 CA 失败；连接与响应体读取期间取消约 0.22/0.33 秒，持续滴流在 30.08 秒触发整体截止。 |
| Android 原生交叉编译 | NDK 28.2.13676358、arm64/API24 可执行原型编译成功；未在设备运行。 |
| Android APK 内 JNI | `emulator-5556 / Hongguo_Release_API35`；145 个 Android 系统可信根；47/48/49 HTTPS/CENC 全部包一致，各 17.3 秒 seek 后包序列一致，完整原生缓存重新读包一致。通过 app_process 调用 APK JNI，未用它操控 App UI。 |
| Android JNI 取消/关闭 | 故障服务器阻塞时，Loader 线程中断 306 ms、跨线程关闭句柄 203 ms 返回，未崩溃。 |
| 工程检查 | 90 项单测通过，Debug/Release Lint 与 APK 构建通过。新格式桥测试覆盖 HEVC 配置、BVC2 原样载荷、AAC 音轨和损坏 NAL 拒绝。 |

首轮 JNI 验证的原生库 SHA-256 为 `81e4d1117c51934b82ad50e26228038d0b3fa7ccebb053b8f104fe947a722202`，大小 5,235,016 字节；已逐字核对 APK 内 `.so` 与构建产物一致。后续网络诊断修复版本见上一节。没有更改包名、版本号或签名身份，也没有发布 Release。

忽略目录内保存 `offline-report.json`、`network-report.json`、`live-cenc-report.json`、`live-https-report.json`、`android-jni-report.json`、`android-cancel-report.json`，真实媒体、URL、密钥材料不纳入 Git。逐帧对比基于解码图像载荷，不包含 Android Surface 合成结果。

## 复现原型

```sh
python3 tools/native/build_media_probe.py --source /path/to/pinned/librempeg
# 从输出 manifest 取 <hash>，不要把另一个构建的报告当作当前产物验证。
python3 tools/native/test_media_probe.py \
  --probe app/build/media-probe/<hash>/media-probe \
  --report app/build/media-probe/offline-report.json
python3 tools/native/test_media_network.py \
  --probe app/build/media-probe/<hash>/media-probe \
  --deadline \
  --report app/build/media-probe/network-report.json
python3 tools/native/build_media_probe.py --source /path/to/pinned/librempeg --android
```

`test_media_probe.py --bvc2 <本地明文样本>` 可重复传入，增加实际 BVC2 逐包/逐帧和 seek 对照。`--encrypted-dir <目录>` 显式启用真实 47/48/49 集对照；目录须包含各集 `episodeN-encrypted.mp4`、`episodeN-kotlin-clear.mp4` 和 `episodeN.spade.txt`。工具本身不请求上游 API。普通合成 CENC 测试在主机使用 FFmpeg 生成样本，App 不依赖这个可执行文件。

## 尚需完成

1. App 功能验收：47/48/49 在线起播和随机 seek、HEVC/BVC2 交替切换、预取自动切集、取消与后台恢复；重点检查 ProgressiveMediaPeriod 与 native 的整体时序。
2. 按既定用户分工，用户操作播放界面，代理检查日志。模拟器此前有已知 EGL 兼容问题，不能将此问题自动归因于新网络链路，也不能据 JNI 通过宣称 App 已验证。
3. 全部门槛通过后删除编译期对照开关与旧媒体 Range/CENC 实现；上游 API 的 URL 包装解密仍属于 API 协议处理，不能随媒体样本解密一起误删。
4. 更新最终链路文档。未来发布时源码包必须含 Mbed TLS 官方归档、固定 librempeg 原始源码、项目补丁及构建脚本；本次已授权发布 v0.1.41，真机界面验收由用户稍后完成。

Mbed TLS 来源：[3.6.7 Release](https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.7)。Media3 接入合同：[ProgressiveMediaExtractor 1.4.1](https://github.com/androidx/media/blob/1.4.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/source/ProgressiveMediaExtractor.java)。
