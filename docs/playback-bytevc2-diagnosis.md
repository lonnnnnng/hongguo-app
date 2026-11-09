# 第 48、49 集只有声音的定位记录

> 下文是定位时的历史结论。v0.1.39 已加入 BVC2 软解和 MP4 轨道识别，并处理软解切回硬解时的 EGL Surface 释放；当前 POCO 真机结果见 [发布记录](release-v0.1.39.md)。

## 现场与诊断包

2026-11-09，Redmi Note 8 Pro（`wsvwypiz7xwslvl7`，Android 16/API 36）复现
《谁让这个文盲修仙的第六季》第 47 集正常，第 48、49 集黑屏转圈、有音频。
剧 ID 为 `7703473850738035737`。

已增加 `PlaybackDiagnostics`，Debug 与 Release 都输出日志。每次选集以 `generation:episode`
标记，同时区分事件所属媒体与当前媒体，避免把上一集释放解码器时的累计帧数当成下一集证据。
记录轨道格式/选中状态/支持等级、实际解码器、视频尺寸、Surface 状态、错误堆栈、
渲染器首帧与界面首帧接受结果；未收到首帧时在 5、15、30、60 秒记录状态和帧计数。
这些日志只观察原有链路，不调整选流、解码或缓存策略。

诊断包版本仍为 `0.1.38 / 24`，使用原正式签名，已在 Redmi 安装并确认 Release 日志实际输出。
APK SHA-256：`e7676be530710ab306fb15e587576c03215594094494aa295fd2029d5f9e5ca6`。
单测 115 项，114 通过、1 项真实接口验收默认跳过；Lint 0 错误、194 警告；Debug/Release 构建通过。

## 已验证的原因

| 集数 | 设备读取来源 | 模型编码 | 解密后 MP4 视频 sample entry | Media3 轨道/首帧 |
|---|---|---|---|---|
| 47 | Range | bytevc1 | hvc1 | 视频 + AAC；视频被选中，MTK HEVC 解码并出首帧 |
| 48 | 完整本地缓存，8,145,514 字节 | bytevc2 | bvc2 | 仅 AAC；没有视频轨道、视频解码器或首帧 |
| 49 | Range，13,469,477 字节 | bytevc2 | bvc2 | 仅 AAC；没有视频轨道、视频解码器或首帧 |

- 19:32:26，第 47 集视频轨道出现 `support=exceeds_capabilities` 与 `hvc1.1.6.L186` 警告，
  但仍被选中，`c2.mtk.hevc.decoder` 出首帧；完整播放渲染 1682 帧。
  因此此前单凭 HEVC 能力警告推断第 48 集失败不成立。
- 19:34:13，第 48 集 `groups=1 videoSelected=false audioSelected=true`；
  5/15/30/60 秒快照均为 `video=none videoCounters=none`，Surface 有效，AAC 帧数持续增加。
- 19:37:19，第 49 集在线读取同样只解析出 AAC，复现不依赖下一集缓存。
- 使用 App 同一签名实现、内置 profile 和相同请求参数重查接口：第 47 集五档清晰度为
  `bytevc1`，48、49 集五档全部为 `bytevc2`。原始 MP4 的 `frma` 与解密后 `stsd`
  均对应保留了 `hvc1` 或 `bvc2`，不是解密代码把视频标识写坏。
- 48、49 集的 `multi_video_model/v1/` 和其返回的 allowlisted `fplay` 均已实际请求；
  五档结果仍全为 `bytevc2`，现有兼容路线没有提供可播放的替代编码。

代码原因是 `NewApiClient.parsePlayback()` 只按 `video_meta.definition` 选中第一条 1080p，
没有像旧 `DirectClient.media()` 和现有 fplay 选流那样过滤 `bytevc2`。
当前 Media3 1.4.1 链路没有识别出 `bvc2` 视频轨道，只播放了 AAC；
`PlayerActivity` 又仅在 `onRenderedFirstFrame()` 收起 loading，没有处理只有音轨的场景。
这共同导致状态一直停留在“连接媒体”或“本地缓存读取中”。

ByteVC2 在此仅按接口 `bytevc2` 与容器 `bvc2` 标识描述，不将其等同于已经核实的标准 H.266。
以上结论覆盖这两集本次返回的资源，不推断所有黑屏均属同一原因。

## 后续修复边界

本轮先定位原因，仅增加诊断日志，尚未改变播放行为。
后续目标是让当前资源可播放，过滤唯一的 ByteVC2 资源不构成修复。
应确认编码后选择对应解码链路，同时保留无视频轨道时的诊断和错误反馈。
旧项目历史及 ByteVC2 支持方案的后续调查见 [旧项目播放历史复核](duanju-playback-history-review.md)。
当前主接口与兼容接口的已测参数均未得到替代编码，不能声称自动回退已能解决。

## 本地证据

证据均在被 Git 忽略的 `app/build/diagnostics-redmi/`：

- `playback-comparison.log`：带集号和代次的 47 → 48 → 49 播放事件。
- `continuous.log`：本次持续采集的完整 App 进程日志。
- `probe/model-summary.txt`：三集各清晰度元数据。
- `probe/mp4-summary.txt`：原始 `frma/stsd` 与处理后 `stsd` 对照。
- `probe/compatibility-summary.txt`：48、49 集兼容接口与 fplay 编码结果。
- `probe/episode*-header.bin`、`probe/episode*-clear-header.bin`：仅用于本地轨道结构核验。

后续复现建议在点击选集前持续采集 `PlaybackDiagnostics`，避免大量系统解码日志覆盖关键事件：

```sh
adb -s wsvwypiz7xwslvl7 logcat -v threadtime -s PlaybackDiagnostics:I '*:S'
```
