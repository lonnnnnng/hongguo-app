# 技术架构

更新：2026-11-28。当前版本 `0.1.61` / versionCode `47`。接口细节见 [接口与签名](api.md)，媒体链路深入说明见 [媒体链路](playback-media-pipeline.md)。

## 技术栈

- Kotlin + Java 17，`compileSdk 35`、`minSdk 24`、`targetSdk 34`。
- UI：AppCompat、Material、RecyclerView、Flexbox、Coil。
- 播放：Media3 ExoPlayer `1.4.1` + 自定义 `ProgressiveMediaSource` 桥接层。
- 原生：librempeg（固定提交 `e375cbb`）+ mbedTLS `3.6.7`，NDK `28.2.13676358`，ABI 为 `arm64-v8a` 与 `armeabi-v7a`。
- 构建：Gradle Kotlin DSL；发布资产由 Python 工具 `tools/release.py` 生成与校验。

## 模块划分

| 目录 | 职责 |
| --- | --- |
| `core/nativeapi/` | 接口、签名、设备身份、响应解析、网页上线时间；参考实现为 [Xanerix/guoapp](https://github.com/Xanerix/guoapp)，见 [接口与签名](api.md) |
| `core/` | 通用模型与缓存（`DirectClient`、`VideoCache`、`CacheDownload`、`CacheMeta`、`SeriesAggregator`） |
| `playback/` | Media3 集成、librempeg 会话、BVC2 解码与渲染、缓存调度、播放看门狗、诊断 |
| `playback/mp4/` | 项目内 MP4 提取器，用于缓存元数据与样本解析 |
| 根包 | 页面、适配器、设置、主题、电视模式判定 |
| `app/src/main/cpp/` | JNI 桥、媒体会话、Range/缓存、CENC 解密 |
| `libs/bvc2/<abi>/` | 随包原生库及对应构建清单 |
| `tools/` | 原生构建、发布打包校验、媒体探针与回归脚本 |

## 页面与入口分流

- `MainActivity`：手机入口，底部导航「榜单 / 历史 / 设置」。启动时若 `TvMode.isTelevision()` 为真，直接转 `TvActivity` 并结束自身。
- `TvActivity`：电视/投影仪入口，另注册 `LEANBACK_LAUNCHER`。包含榜单、搜索、历史、设置、详情、系列，四列 `GridLayoutManager` 与焦点恢复。
- `RankingFragment` / `LibraryFragment`：榜单首页与分类流。
- `SearchActivity`、`DetailActivity`、`PlayerActivity`、`SettingsFragment`：搜索、详情、播放、设置。
- 历史入口：手机 `HistoryFragment` 与电视历史卡片先进入详情，用户确认继续后才进入播放器；手机通过 `fromHistory` 识别入口并展示已保存集数。
- `AppDialog`：设置单选、缓存清理、版本更新、榜单提示与历史删除共用圆角卡片、深浅色资源、可滚动正文、焦点与按钮。
- 不提供手机/电视手动切换；`TvMode` 同时检查 `UiModeManager` 与 `Configuration.uiMode`。

## 数据流

1. **榜单**：`rankingPage(selection, cursor)` → 解析 `cell_selector`（分类/榜型/题材）与 `cell_data`（剧集/人物），按 `selection` 隔离游标与缓存。
2. **搜索**：`searchPage(keyword, cursor)` 固定 `tab_type=29`，续页沿用服务端 `search_id` 与 `passback`；关键词变化时旧请求整体丢弃。
3. **详情**：`detail(seriesId)` 校验返回剧 ID 与集号，禁播/缺集保留原始集号；`seasons()` 读取系列关系，`seasonOnlineDates()` 逐季从网页详情补上线时间。
4. **播放**：`episodeVideoId()` 按集号取 `vid` → `playback()` 取播放模型 → 播放器加载。
   同身份先请求 api5 B 域的 V5 `video_tab`；未返回分集模型时回退 api5 A 域的两条 player V5 入口，均无可用模型后才轮换设备，最后保留旧签名兼容链。
   `video_tab` 使用 7.3.5.32 目录身份和 GET 签名，player 入口使用 7.4.3.32 请求体签名；player 批量备用入口省略 `X-Helios`。所有签名在请求间隔放行后生成，共用分集校验、清晰度、密钥和备用地址解析。
   Medusa 使用带 `A` 前缀的进程标识，同步写入顶层字段 16 和设备环境；完整 POST/GET 签名与上游发布模块的固定向量比较。
   手机 `PlayerActivity`、电视 `TvActivity` 与缓存预取共用这一接口层，ByteVC2 原生解码链不变。

## 播放管线

- `LibrempegMedia` 把 librempeg 输出的压缩样本桥接为 Media3 的 `ProgressiveMediaSource`；`PacketExtractor` 负责样本队列与时间轴，Media3 继续管理缓冲、时钟与倍速。
- 视频轨：AVC/HEVC 走系统 `MediaCodec` 硬解；`video/x-bytevc2` 由 `HongguoRenderersFactory` 追加的 `Bvc2VideoRenderer` 软解，音频时钟与丢帧仍由 Media3 统一调度。
- 网络与解密：`LibrempegSession` 完成 HTTPS Range、最多 5 次 HTTPS 重定向、严格证书校验（信任根来自 `MediaTrustRoots` 快照）、CENC 解密与 MP4 转封装；`NativeRemoteVideo` 是纯 Kotlin 的等价实现，供对照与测试。
- 缓存：当前集边播边缓存（`CurrentEpisodeCache`），下集完整预取（`startPrefetch`），详情页交给 `EpisodeCacheService` 的全局 8 个工作线程缓存整季；所有入口共用 `VideoCache` 的分集 MP4 和原子发布，播放直接命中已完成文件，`CacheMeta` 记录清晰度。缓存提供占用统计和用户主动清理，不按容量自动淘汰。
- 更新：设置页和电视设置访问公开 GitHub latest Release API，比较版本并按设备 ABI 打开对应 APK 下载；不携带 GitHub 凭据。
- 预取时机：起播 2 秒且缓冲余量超过 5 秒后启动，失败按冷却重试。
- 恢复策略：解码/容器错误先切备用地址（`alternatives`），再重新请求播放模型，最后展示错误页；`PlaybackWatchdog` 在播放位置 20 秒未前进时按同一顺序恢复；提前 `ENDED` 且距片尾超过 2 秒也按失败处理。
- 跨季接续：本季末集自然播完后，按 `season_index` 选择下一季第 1 集；仅在前台且用户手动恢复播放时授权接续。

## 线程与生命周期

- 接口与媒体读写全部在 IO 线程或 Media3 loader 线程；主线程只做 UI 更新。
- `TaskCancellation` 贯穿请求、预取与转封装；页面销毁、切集、改词取消页面任务，主动整季下载由服务独立持有。
- `EpisodeCacheService` 使用 dataSync 前台通知、带超时并定期续期的部分唤醒锁和持久队列；离开详情页不停止，通知可取消全部任务，完成/取消释放资源；系统重建服务后跳过完整缓存。
- 主动整季下载使用独立前台媒体请求，避免播放页退后台时的预取门禁阻止缓存；播放器的自动预取策略保持原有语义。
- `CacheBackgroundAccess` 提供电池优化豁免引导，解决深度 Doze 对网络与唤醒锁的限制。Android 13+ 首次下载请求通知权限，拒绝通知不会阻止服务启动。
- `MediaBackgroundGate` 以页面租约决定后台下载是否允许，旧页面不能覆盖新页面策略。
- 电视播放页强制夜间外观，不影响手机持久化的主题设置。

## 构建与校验

- `app/build.gradle.kts` 的 `verifyBvc2Library` 校验两份 `build-manifest*.json`、原生库、JNI 与源码摘要一致。
- `splits.abi` 只启用 `arm64-v8a` 与 `armeabi-v7a`，关闭 universal APK：一次 `assembleRelease` 生成两个单 ABI 包，手机与 32 位投影仪分别安装。
- `verifyReleaseSigning` 在缺少正式签名材料时中止 Release 构建。
- 发布只通过 `release.yml` 的 `workflow_dispatch` 启动，普通推送与 PR 不运行 Actions。单个 job 读取最新 `main`、恢复 Gradle 缓存、编译双 ABI 正式包并创建 Release，不运行单测、Lint 或 Debug 构建。
- 发布工具 `tools/release.py` 的 `build` 只启动一次正式构建，`package` 对每个 APK 检查一次签名、版本、ABI 与 Git 提交并生成摘要；诊断用的 `check`、`verify` 不在发布时重复运行。单测见 `tools/test_release.py`。
- 常规检查：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。v0.1.64 共 252 项测试，0 失败、10 项联网探针默认跳过，Lint 0 错误，双 ABI Debug 构建成功；后台缓存服务覆盖 Android 9/14，当前没有真机进行厂商系统下未充电锁屏验收。播放入口既有验证见 [接口与签名](api.md#播放恢复验证)。

## 相关文档

- [接口与签名](api.md)
- [媒体链路](playback-media-pipeline.md)
- [电视端](television.md)
- [路线图](roadmap.md)
- [构建与分发](releasing.md)
