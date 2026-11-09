# v0.1.39 发布记录

- 日期：2026-11-09（北京时间）；私有仓库 `lonnnnnng/hongguo-app`。
- 分支：`codex/new-api-playback`；版本 `0.1.39 / 25`，包名 `com.duanju.player`。

## 变更

- 识别 MP4 的 `bvc2` 视频轨道，使用独立 librempeg BVC2 软解，保留原有 HEVC 硬解。当前集 Range 与完整缓存统一使用支持 BVC2 的提取器，不再过滤唯一可用资源。
- 软解释放 EGL/Surface 后再切入硬解，避免切回 HEVC 时出现窗口占用错误；保留解码重排 PTS、seek/flush 和 EOS 排空。
- Debug/Release 均记录首帧、轨道、解码器、Surface、播放状态和帧计数，便于继续定位播放问题。
- 移除接口配方设置、启动刷新、内置配方、下载验签和旧请求栈；保留新版内置 profile 与下集完整预取。

## POCO 真机验收

使用最终正式签名 Release APK，全新安装到 POCO F2 Pro（`31936bb6`，Android 16/API 36，arm64），Wi-Fi 已 VALIDATED。

首页真实卡片/封面、热播榜与目标剧详情加载成功。设置显示 v0.1.39，配方入口消失。本次搜索输入被用户直接打开目标播放页替代，不计为独立搜索验收。

目标剧《谁让这个文盲修仙的第六季》，剧 ID `7703473850738035737`：

| 集数/场景 | 观察结果 |
| --- | --- |
| 47，Range 在线 | `c2.qti.hevc.decoder`，选择后约 853ms 接受首帧，完整渲染 1682/1682 帧、零丢帧 |
| 48，预取缓存 | 8,145,514 字节，`librempeg-bvc2`，约 300ms 出画；截图确认实际画面 |
| 48→49 自然连播 | 48 集从头完整渲染 1807/1807 帧、零丢帧；结束后自动选择缓存 49 集，约 309ms 接受首帧 |
| 49，缓存连续播放 | 13,469,477 字节，完整渲染 2094/2094 帧、零丢帧，并继续自动切入 50 集 |
| 50，缓存连续播放 | 完整渲染 1809/1809 帧、零丢帧 |
| 55/56、58/59 往返切集 | BVC2 软解与高通 HEVC 硬解多次切换均收到有效首帧 |

本次未见播放器错误，音频时钟与视频帧持续推进；没有做逐帧口型同步验收。BVC2 在线 Range、随机 seek 的本次 POCO 覆盖不等同于上述缓存整集验证。

期间 ADB 中文输入失败及两套布局工具争用 UiAutomation 服务，均属于测试工具进程；红果进程保持存活，错误未记为播放失败。失败的 XML dump 产生的旧文件不作为验收证据。

本地截图与日志位于被忽略的 `app/build/release-v0.1.39/acceptance/`，不随源码分发。

## 构建与产物

执行 `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:lintRelease :app:assembleRelease`，77 项单测全部通过，两种 Lint 均 0 错误、195 警告，Debug/Release 构建成功。旧配方测试随已删除实现一并移除。

- 全流程验收 APK：15,648,140 字节，SHA-256：`e4321c7c60063abc31c2a446696590f690bc5414d4836471bd588ccf3796fb1d`。
- 发布前在最终提交后重新生成 APK 的 Git 来源元数据，核对 DEX、资源与 native 库和上述验收包一致；最终分发包的哈希以 Release 中 `SHA256SUMS` 为准。
- 正式签名证书 SHA-256：`660d706e5c983117554f75a3a540cab5abb905c5f740876314575c754a6a28f6`，与 v0.1.38 相同。
- 保持 Android API24+、arm64 支持范围；APK 内包含原 profile 和固定来源 BVC2 库，不包含接口配方。

Release 附正式 APK、对应源码、GPL 许可与 SHA256SUMS。源码包包含固定版本 `vendor/librempeg/`、JNI/Java 实现、构建脚本、库及许可；不包含签名私钥、本机 SDK 路径、媒体、动态地址或诊断日志。正式签名安装可覆盖升级，自行重签构建的安装方式见源码包 `SOURCE_BUILD.md`。
