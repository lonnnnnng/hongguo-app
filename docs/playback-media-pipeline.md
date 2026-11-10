# 播放媒体链路与组件职责

- 作者：long。
- 更新：2026-11-10，北京时间。
- 源码版本：v0.1.40 / versionCode 26。
- v0.1.39 APK 基线提交为 `bc35a90c94b45b933697e6618d8207795350c684`；本文记录 v0.1.40 已发布的 FFmpegKitNext 移除与缓存尺寸探测实现。

**v0.1.41 迁移提示**：已接入 librempeg 原生网络、CENC 解密、Media3 样本桥及下集转封装，并增加当前集共享分段缓存、后台补洞和播放优先调度；旧链路仅保留编译期对照。下文表格描述 v0.1.40 已发布基线，最新实现和逐项验收状态见 [librempeg 媒体迁移](librempeg-media-migration.md)。缓存改造前已完成 POCO 上 1～102 集手动起播检查；本轮缓存改造的 App 界面和自动切集仍需单独验收，不能引用旧版本结果替代。

## 1. 先区分容器、编码、加密和解码

| 概念 | 本项目示例 | 作用 |
| --- | --- | --- |
| 容器 | MP4 | 组织视频、音频、时间戳、索引和加密信息。 |
| 视频编码 | HEVC/H.265、ByteVC2 | 决定压缩数据如何还原为画面，需要对应的解码器。 |
| 音频编码 | AAC | 独立音轨，能播放音频不代表视频也能解码。 |
| 加密/解密 | CENC AES-CTR | 加密保护压缩样本，解密后仍保留原视频编码。 |
| 解复用 | MP4 Extractor/demuxer | 从容器中提取轨道、时间戳与压缩样本。 |
| 解码 | MediaCodec、BVC2 decoder | 将压缩样本还原成视频帧或音频采样。 |
| 转封装/转码 | `-c copy` / 解码后重新编码 | 转封装保留原压缩编码；转码才会重新编码，不能混用这两个概念。 |

下载成功、解密成功和视频出画是不同的验收条件。保存了完整 MP4 不代表播放器具备其视频解码能力。

本次已测资源的对应关系：

| 接口 `codec_type` | 解密后 MP4 视频标识 | 已验证的播放方式 |
| --- | --- | --- |
| `bytevc1` | `hvc1`，Media3 识别为 `video/hevc` | 第 47 集在 Redmi/POCO 使用设备 HEVC 硬解。 |
| `bytevc2` | `bvc2`，项目映射为 `video/x-bytevc2` | 第 48/49 集使用新增 librempeg BVC2 软解。 |

HEVC 是 H.265 的名称；ByteVC1 是接口标签，在已测样本中对应 HEVC，不应把它们机械地统计为两种独立码流。ByteVC2 不能直接等同于标准 H.266/VVC。具体能否硬解还取决于设备、系统 codec 和流参数，不能由这些样本推断所有手机的硬件能力。

第 47/48/49 集原始 MP4 中均发现加密轨道，需解密；接口和客户端也保留明文资源分支，不能假设所有上游资源永远加密。证据见 [故障定位记录](playback-bytevc2-diagnosis.md)。

## 2. 主要组件分别负责什么

| 部分 | v0.1.39 实际职责 | v0.1.40 实际职责 |
| --- | --- | --- |
| App 内 `NativeRemoteVideo` + `NativeMediaCrypto` | Range 下载、密钥派生、支持的 MP4/CENC 索引解析、按范围解密；明文资源直接读取。 | 保留；不解码视频、不转码。 |
| FFmpegKitNext 9.0.2 | 仅通过 `FFprobeKit` 读取缓存文件视频宽高，供播放前布局使用。 | 本次移除依赖、调用、本地 AAR/POM 和混淆规则。 |
| `CachedVideoSize` + 项目 MP4 Extractor | v0.1.39 尚未使用。 | 读取轨道宽高、旋转和像素比例；只解析元数据，不读取或解码样本。 |
| 从 librempeg 编译的 `libhongguo_bvc2.so` | BVC2 软解、必要的像素格式转换；配套 JNI/EGL 向 Surface 输出画面。 | 保留；不含网络、MP4 解复用/CENC 解密或 FFmpeg CLI。 |

Media3 仍是播放器骨架：管理时钟、音轨、seek、缓冲、倍速和 Renderer。HEVC 继续交给 Android MediaCodec；BVC2 才进入专用软解。上述组件不是完整 App 的所有依赖。

## 3. 当前集在线与下集预取的数据流

```mermaid
flowchart TD
    API[NewApiClient 获取地址及加密信息] --> R[NativeRemoteVideo 请求 HTTP Range]
    R --> E{资源是否加密}
    E -->|是| C[NativeMediaCrypto 解析索引并按范围解密]
    E -->|否| P[保留明文字节]
    C --> B[可读取的明文 MP4 字节]
    P --> B
    B -->|当前集| D[NativeVideoDataSource]
    B -->|下一集| T[独立临时文件 写完并 fsync]
    T --> F[原子发布完整缓存 MP4]
    F -->|命中缓存| L[DefaultDataSource 读取本地文件]
    D --> X[项目 MP4 Extractor]
    L --> X
    X --> H[HEVC 进入系统 MediaCodec]
    X --> V[BVC2 进入 librempeg 软解及 EGL 渲染]
    X --> A[AAC 进入 Media3 音频 Renderer]
```

入口为 [PlayerActivity.kt](../app/src/main/java/com/duanju/player/PlayerActivity.kt) 的 `playDirect()` 和 `prefetchEpisode()`。

- 当前集先检查完整缓存；未命中时创建独立远端会话，`prepare()` 后把 DataSource 交给 Media3。
- 当前集首帧显示后开始预取下一集，避免起播时两路请求竞争带宽。在线播放本身不会自动生成完整本地缓存。
- 预取按 512 KiB 循环调用同一套远端读取/解密代码，直到资源总长度；写完执行 `fsync`，再发布成品。
- 切集命中缓存后直接读取已经解密的 MP4，不再次请求模型或进行 CENC 解密。
- 在线流和缓存文件使用同一套支持 `bvc2` 的 MP4 Extractor，预取文件保留原编码，不转成 HEVC。

## 4. App 内 Range/CENC 实现

### 4.1 来源与实现位置

它们是随 App 维护的 Kotlin 源码，并非额外的二进制依赖，也不是从零发明的算法。直接改编自 `N3urda/hongguoTV` 的 `eea73e6a45569a2cbbb9440f7cd5290c459b0b70`；更早来源为 `woshishiq1/drpys` 的 `22261adfa31435e3b3ef5a730b8a2a75bcaf1715`。来源和许可见 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。类名中的 `Native` 不表示这些类本身运行在 C/C++ 中。

| 文件/方法 | 实现内容 |
| --- | --- |
| [NewApiClient.kt](../app/src/main/java/com/duanju/player/core/nativeapi/NewApiClient.kt)：`parsePlayback()` | 解析播放模型；主接口读取 `encrypt_info.encrypt`，加密时要求 `cenc-aes-ctr` 和有效 `spade_a`。 |
| 同文件：`referencePlayback()` | 兼容 fplay 路径处理地址及可选 `spade_a`；当前以其是否存在判定媒体加密。 |
| [NativeRemoteVideo.kt](../app/src/main/java/com/duanju/player/core/nativeapi/NativeRemoteVideo.kt)：`prepare()/range()/read()` | 获取前缀与索引，校验 Range，按绝对文件偏移读取并调用解密。 |
| [NativeMediaCrypto.kt](../app/src/main/java/com/duanju/player/core/nativeapi/NativeMediaCrypto.kt)：`deriveKey()/prepare()/decrypt()` | 派生 AES-128 内容密钥，建立加密区间索引，处理跨范围和子样本的 CTR 偏移。 |
| [NativeBytes.kt](../app/src/main/java/com/duanju/player/core/nativeapi/NativeBytes.kt)：`aes()` | 调用平台 `javax.crypto.Cipher` 执行 `AES/CTR/NoPadding` 等运算；没有手写 AES 轮函数。 |
| [NativeVideoDataSource.kt](../app/src/main/java/com/duanju/player/core/nativeapi/NativeVideoDataSource.kt) | 将绝对字节读取包装成 Media3 DataSource，内部每次补充最多 512 KiB。 |

`decryptUrl()` 解的是兼容接口中被包裹的 URL，与解密视频样本是两件事。请求签名、URL 编码、`spade_a` 派生和 CENC 解密也不能混为一个步骤。

### 4.2 解密过程

1. `deriveKey()` 将上游 `spade_a` 中的密钥材料还原为 16 字节内容密钥。
2. `prepare()` 先读最多 256 KiB 前缀；加密资源需要更多索引时继续读取到 `moov` 结束。
3. `NativeMediaCrypto.prepare()` 遍历轨道，用样本大小、chunk 偏移、辅助加密信息建立区间表；为每个区间保存样本 IV 和此前已消耗的加密字节数。
4. 复制 MP4 头，将 `encv/enca` 恢复为 `frma` 指定的原始编码，并处理加密描述；不能把所有视频强写为 `hvc1`。
5. `decrypt()` 用二分查找定位与当前范围重叠的区间，调整 AES-CTR counter 和块内偏移，只解密受保护字节。输出仍处在原文件字节坐标系中，保留原压缩样本。

### 4.3 支持边界和取消

- 生产 URL 只允许 HTTPS；HTTP 仅用于本机测试地址。禁止自动重定向。
- 要求 HTTP 206，严格核对 `Content-Range` 起止、总长、实际长度和可选 Content-Length；同一会话总长不得变化。不接受额外的 HTTP 内容压缩。
- 连接/读取超时分别为 10/15 秒，单次 Range 还有 30 秒整体截止；不是整个播放只能运行 30 秒。
- 加密 MP4 要求 `ftyp` 后紧接 `moov`，索引不超过 8 MiB；解析覆盖当前支持的 `stsz/stsc/stco|co64/saiz/saio` 布局、8 字节样本 IV 和受支持的子样本信息。尾部 moov、不同 IV/辅助索引布局、分片 MP4 或其它加密方案不能假定可用。
- 明文 MP4 跳过上述 CENC 索引解析，仍要求正确 Range；最终容器是否可播放由 Extractor 决定。
- `DataSource.close()` 取消在途读取但保留会话，可供 seek 重新打开；切集/退出时关闭整个 `NativeRemoteVideo` 会话。
- 它是特定协议的解密实现，不能宣称可处理任意 DRM 或自动取得任意资源的密钥。

### 4.4 预取成品约束

[CacheDownload.kt](../app/src/main/java/com/duanju/player/core/CacheDownload.kt) 的生产 Range 入口是 `write()`：独立 `.tmp`、默认 10 分钟整体截止、父子取消信号、写完再次检查取消、锁内原子发布、已有完整成品优先。取消或异常不得把残片发布为正式 `.mp4`。`VideoCache` 保护正在播放/写入的文件并执行 LRU，`CacheMeta` 记录清晰度。

同文件仍有旧异步任务适配方法 `run()` 和相关单测；它的存在不代表当前生产预取仍执行 FFmpeg。

## 5. FFmpegKitNext：已发布版用途与移除范围

FFmpegKitNext 封装 Android 调用 FFmpeg/FFprobe 的接口。完整工具链可以按编译配置解复用、转封装、解码、编码、读取媒体信息，并对支持的加密媒体使用调用方提供的密钥。它不是只能解密，也不会自动知道红果的签名或 `spade_a` 派生规则。

旧版采用 CDN 下载 + `-decryption_key ... -c copy` 输出完整未加密 MP4，随后 Media3 调用设备解码器。预取也复用这个路径。旧版通过接口和参数取得 HEVC，同时跳过 ByteVC2；历史“能缓存、能播”不证明旧库已经解码过 ByteVC2。出处见 [旧项目播放历史复核](duanju-playback-history-review.md)。

v0.1.39 的生产代码只剩 [DirectClient.kt](../app/src/main/java/com/duanju/player/core/DirectClient.kt) 中 `probeSize()` 调用 `FFprobeKit.getMediaInformation()` 取得宽高，供 `playDirect()` 缓存命中和 `probeCachedAspect()` 的布局预设使用；失败返回 null，由后续视频尺寸事件补充。

v0.1.40 改为 [CachedVideoSize.kt](../app/src/main/java/com/duanju/player/playback/CachedVideoSize.kt)：通过同一套支持 `bvc2` 的 MP4 Extractor 读取视频轨道 `Format`。`FLAG_READ_TRACK_METADATA_ONLY` 让提取器跳过未解析的数据块，在轨道格式输出后、读取样本之前结束；`RandomAccessFile` 支持 seek 到尾部 `moov`，不扫描整集载荷、不初始化解码器。

探测累计读取和单个元数据 atom 上限均为 8 MiB，最多处理 1024 次提取循环；损坏、截断、没有有效视频轨道或线程取消均回退 `null`，不阻止播放器尝试播放。宽高按像素比例和旋转角转为展示尺寸，首帧后的尺寸回调使用同一换算，避免预设比例与播放比例跳变。它仅支持现有非分片 MP4 提取器支持的布局，不能替代通用媒体探测工具。

v0.1.40 已删除 `ffmpeg-kit-next:9.0.2` 依赖、本地 Maven 仓库 AAR/POM 和 FFmpegKit R8 规则；下载、解密、预取及 librempeg 解码不依赖这项替换。

此前本项目的 AAR 已检查到常规 HEVC/VVC 代码，但没有取得它可解码本次 `bvc2` 样本的证据。标准 VVC 支持不能替代 BVC2 支持。即便命令行能够解某种编码，也不会自动成为 Media3 的实时 Renderer，仍需要接口适配或先转码。

## 6. librempeg：完整框架与当前专用解码库

### 6.1 本项目打包内容

固定源码为 librempeg `e375cbb14fc3ba0ce86703465b441b891270d599`。当前只向 APK 打包 `libs/bvc2/arm64-v8a/libhongguo_bvc2.so`，API24+、arm64-v8a。

- 启用 BVC2/VVC decoder，静态链接 `libavcodec`、`libavutil`、`libswscale` 和本项目 JNI；同时启用 VVC 是固定源码的 ARM 优化依赖，不代表 App 已开放标准 VVC 播放。
- 禁用网络、`libavformat` 和命令行程序，关闭 AGPL 组件；编译配置保留 avfilter 以满足固定源码依赖，但最终 JNI 链接列表没有 `libavfilter.a`。
- 只导出 JNI 入口，隐藏其余符号，避免通用 `libav*` 符号进入 App 全局动态符号表。重建后必须保留这层隔离。
- 普通 Gradle 构建校验预编译库与 JNI/Surface 源码哈希，再打包；修改 C++ 后必须先重建库。

配置与命令见 [build-manifest.json](../libs/bvc2/build-manifest.json)、[build_bvc2.py](../tools/native/build_bvc2.py)、[库说明](../libs/bvc2/README.md) 和 [SOURCE_BUILD.md](../SOURCE_BUILD.md)。

### 6.2 进入 Media3 的实现

1. [MP4 AtomParsers](../app/src/main/java/com/duanju/player/playback/mp4/AtomParsers.java) 识别 `bvc2` sample entry，输出 `video/x-bytevc2`；BVC2 样本保留四字节 NAL 长度前缀，不能沿用 AVC/HEVC 的 Annex B 转换。
2. [HongguoRenderersFactory.kt](../app/src/main/java/com/duanju/player/playback/HongguoRenderersFactory.kt) 保留默认 Renderer 并加入 BVC2 Renderer，按实际轨道 MIME 选择，不靠文件扩展名判断编码。
3. [Bvc2Decoder.java](../app/src/main/java/com/duanju/player/playback/Bvc2Decoder.java) 通过独立工作线程处理输入、重排、输出队列、EOS 和 seek 代次；JNI 后端创建时传入 4 个解码线程。
4. [bvc2_jni.cpp](../app/src/main/cpp/bvc2_jni.cpp) 复制压缩样本到带 padding 的引用计数包，调用 send/receive；输出取真实 `AVFrame.pts`，按 stride 复制到独立 YUV 缓冲。非 8 位 4:2:0 输出先通过 swscale 转为该像素布局。
5. [bvc2_surface.h](../app/src/main/cpp/bvc2_surface.h) 使用 EGL/OpenGL 将 YUV 输出到 Surface，处理颜色空间、full/limited range 和旋转；展示尺寸单独考虑像素比例。Media3 继续掌握音频时钟和帧调度。

没有包含通用 HDR 色调映射能力，不能用“能转换高位深像素”推断 HDR 显示已正确支持。

### 6.3 必须保持的解码契约

- send 返回 EAGAIN 时输入尚未接受，必须接收旧输出后重发同一包，不能丢包。
- 一个输入可能暂时没有输出，也可能对应多个输出；不能按每输入一包必出一帧实现。
- EOS 发送空包后排空延迟帧，到 EOF 才通知播放器结束。
- seek/flush 丢弃旧代次帧，并按实际帧 PTS 过滤 seek 点之前的输出；flush 不等于 EOS 排空。
- 帧缓冲与 codec 生命周期分离，Surface 渲染后释放输出；退出时等待解码线程结束再释放 codec。
- 更换输出或软解切回硬解前释放 EGL/ANativeWindow 连接。此前“48 能播、47 报错”涉及此处，不能只验证单一编码连续播放。

## 7. 能否统一为一个库

| 能力 | 当前 App 实现 | v0.1.39 FFmpegKitNext 职责 | 当前 BVC2 专用库 | 扩展完整 librempeg 的可行性 |
| --- | --- | --- | --- | --- |
| HTTP Range | 已实现并用于生产 | 已不使用 | 未编入 | 源码 HTTP 支持 Range/seek；Android HTTPS 还需 TLS 后端和证书方案。 |
| MP4/CENC 解密 | 已实现特定布局 | 旧版用过完整文件解密 | 未编入 | MOV demuxer 有 CENC 处理，但必须提供正确内容密钥并验证样本。 |
| 明文媒体读取 | 直接 Range 读取 | 工具链有通用读取能力 | 只接收压缩样本 | 启用对应文件/网络协议与 demuxer 后可以读取。 |
| 缓存宽高探测 | `CachedVideoSize` 复用 MP4 Extractor 的轨道 `Format`，不解码样本 | FFprobeKit 读取宽高，现已从工作树移除 | 解码后能得到帧宽高，不是通用文件探测 | 可通过 avformat/codec 参数探测，无需必然打包 ffprobe CLI。 |
| ByteVC2 视频解码 | 不负责 | v0.1.39 AAR 未验证支持（本次已移除） | 已接入并实测 | 固定源码包含独立 BVC2 decoder。 |
| HEVC 硬解、音频、播放控制 | Media3/Android 负责 | 不是当前播放后端 | 不负责 | 即便统一媒体底层，仍需播放器、硬解交接与渲染适配。 |

完整 librempeg 的候选能力已按固定源码核对：`libavformat/http.c` 的 Range/seek、`libavformat/mov.c` 的 `mov_read_saiz/saio/senc`、`cenc_scheme_decrypt/cenc_filter` 和 `decryption_key/decryption_keys` 参数、`fftools/ffprobe.c` 的媒体宽高读取。对应源码随 v0.1.39 Release 源码包的 `vendor/librempeg/` 提供；上游地址为 [固定 revision](https://github.com/librempeg/librempeg/tree/e375cbb14fc3ba0ce86703465b441b891270d599)。这属于源码能力证据，不是本 App 已完成的集成或性能验证。

“只使用 librempeg”还需明确两处接口差异：

1. libavformat 的 CENC 解密通常输出已解密压缩包，当前 Kotlin 方案输出保留原文件偏移的明文 MP4 字节。前者不能直接塞进现有 DataSource 当成同一接口；需要新的 Media3 SampleStream/Extractor 桥，或转封装为媒体文件/流。
2. 新版 API 请求、profile、签名、`spade_a` 密钥派生、下一集任务、缓存 LRU、取消和 UI 不会由通用多媒体库自动完成。缓存若改用 libavformat 输出包，需要 muxer 写成完整文件并保留成品发布规则；无需因此改成重新编码视频。

因此可以研究统一原生媒体底层，但不会只剩一个库、没有 App 业务适配。将 HTTPS 也放进 native 还可能引入 TLS 依赖；保留 Android 网络栈并通过自定义 AVIO 喂数据是另一种候选，仍需 JNI 适配和验证。

v0.1.40 已用项目 MP4 Extractor 的 `Format` 替换 FFprobe 宽高读取，并移除 FFmpegKitNext。Range/CENC 代码、Media3 播放骨架与 BVC2 专用库继续各自承担原职责；这项改动不迁移播放后端。

## 8. 性能和效率应如何理解

目前没有同机、同资源、同网络条件下的 Kotlin CENC 与 FFmpegKit/librempeg CENC 对照基准，不能宣称任一方案纯解密速度更快。

| 维度 | 已知结构特点 | 不能直接推出的结论 |
| --- | --- | --- |
| 首次播放等待 | 当前 Range 路径不等整集完成即可交给播放器；旧 App 先落盘再播放。 | 不表示 FFmpeg 本身不能做流式处理，也不证明 Kotlin AES 更快。 |
| CPU 与内存 | 当前代码每段分配/复制 ByteArray，按区间计算 CTR，并创建 Cipher；native 方案也有索引、缓冲和 JNI 成本。 | `Native` 类名或 C/C++ 语言不代表必然更快、更省内存。 |
| 网络 | 小范围读取利于 seek 和取消；当前顺序预取有多次 Range 请求，全部完成仍需下载整集。 | Range 不保证总下载时间优于一次连续传输。 |
| 磁盘 | 当前集在线不必落整集；下一集仍完整写入、fsync 并受 LRU 管理。 | “在线解密”不等于预取不能落盘，也不等于任何缓存都不占磁盘。 |
| 解码 | HEVC 保持设备硬解；BVC2 使用 CPU 软解并做 YUV 上传。 | 1×整集通过不保证 4×、高分辨率或长时间热降频后仍流畅。 |
| 包体与维护 | 删除只服务宽高探测的旧 AAR 可减少依赖；扩编 librempeg 会增加组件及 native 调试面。 | 依赖数量减少不必然减少总体维护成本。 |

未来比较应分开测：本地相同加密 MP4 的纯解密吞吐/CPU/内存、在线首帧/seek/网络字节、完整预取耗时/落盘量，以及 BVC2 连续解码帧率/耗电/温度。使用相同设备、码流、清晰度、缓存状态，重复采样；不要把“缓存已有文件”“网络快了”误计为解密器优化。

## 9. 验证与维护注意点

### 9.1 当前证据

[v0.1.39 发布记录](release-v0.1.39.md) 记录 POCO F2 Pro、Android 16/API36：47 集 Range/HEVC 完整渲染 1682 帧；48→49→50 集缓存 BVC2 自然连播，分别完整渲染 1807、2094、1809 帧且零丢帧，多次软硬解切换成功。这证明所测样本在该设备可用，不替代其它机型、随机 seek、更多媒体布局或逐帧口型同步验收。原始故障及早期 Redmi 诊断为历史记录，不应按旧结论描述修复后的运行状态。

v0.1.40 发布构建包含 85 项单测通过、Debug/Release Lint 0 错误和 Debug/Release APK 构建成功。Release APK 从 v0.1.39 的 15,648,140 字节缩小到 6,209,048 字节；依赖图与 APK DEX 均不含 FFmpegKit，BVC2 native 库保持 v0.1.39 基线。真机验收由用户进行，未将模拟器 EGL 表现记为本版本的真机结果。

在 `Hongguo_Release_API35` 上，官方 v0.1.39 与本地改造包均曾在 HEVC 切换到 BVC2 后出现 `EGL_BAD_SURFACE`；用户反馈手机播放正常。因此该现象按用户判断视为模拟器兼容性问题，本次不改变 EGL renderer 或 native 库。

### 9.2 代码修改后的验证入口

| 修改范围 | 现有验证入口与应检查内容 |
| --- | --- |
| 密钥与 CTR | `NativeMediaCryptoTest`：派生固定向量、样本 IV、范围起点/非对齐偏移；它没有覆盖每一种真实 MP4 布局。 |
| Range/DataSource | `NativeRemoteVideoTest`：明文跨前缀范围、seek、全文件组装、错误 Content-Range、会话关闭。 |
| 预取/取消 | `CacheDownloadTest`、`TaskCancellationTest`、`VideoCacheTest`：超时取消、原子成品发布与保护规则。 |
| 缓存尺寸 | `CachedVideoSizeTest`：HEVC/BVC2、尾部索引、旋转与像素比例、纯音频和损坏文件回退；`Bvc2ExtractorTest` 拦截读取以确认元数据模式不读取 `mdat` 样本载荷。 |
| BVC2 提取与调度 | `Bvc2ExtractorTest`、`Bvc2DecoderTest`：轨道识别、样本原样交付、seek、延迟重排、EAGAIN、flush 与释放。 |
| Native 真实解码 | 必须用真实授权样本在目标设备验证，JVM fake backend 测试不能证明 native 输出正确。 |

`bvc2-container-fixture.mp4` 是合成 AVC 载荷改容器标识的测试样本，只能验证 Extractor；不能拿它证明 BVC2 解码。来源见 [样本 README](../app/src/test/resources/media/README.md)。

工程检查命令为 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；发布时增加 Release Lint/构建和同签名核对。修改 JNI 后先运行 `python3 tools/native/build_bvc2.py`，再验证 manifest 哈希、导出符号和动态依赖。不能只改 C++ 源码却继续分发旧 `.so`。

### 9.3 排查与交付

- 排查顺序为模型/加密标记 → Range 完整性 → 明文容器原始 codec → 轨道是否被识别和选中 → 解码器 → 首帧/Surface → 时间戳与持续帧数。不要看到 AAC 正常就认定解密、视频轨道和解码均正常。
- `PlaybackDiagnostics` 在 Release 也记录轨道、解码器、首帧、Surface、错误和计数；用 `generation:episode` 对齐事件，上一集释放的累计计数不能作为下一集已出帧的证据。
- `librempeg-bvc2` 是视频解码器日志名；旧版诊断中出现 `FFprobe` 指的是媒体探测，不代表 FFmpeg 参与 CENC 解密。
- 日志和截图保留在忽略目录，文档使用摘要；不把完整签名 URL、内容密钥、抓取媒体或签名私钥放进源码/Release。
- 许可、上游固定 revision、NDK 版本、二进制与源码哈希需要随变更维护。对应源码交付遵循 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)、[构建安装说明](../SOURCE_BUILD.md) 和 [发布规则](releasing.md)。当前资料里的公开配方/旧接口仅保留历史语义。
