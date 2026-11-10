# 播放、榜单及发布可靠性修复

本文记录 `codex/new-api-playback` 在 v0.1.42 后的可靠性修复，纳入 v0.1.43 / versionCode 29，发布及真机验收边界见 [发布记录](release-v0.1.43.md)。

## 六项问题与处理

| 问题 | 当前处理 | 实现及验证入口 |
| --- | --- | --- |
| 准备播放失败或退出时，全局后台下载开关没有恢复 | 页面持有可关闭的调度租约；准备阶段就获取，失败/销毁均释放；较旧页面不能覆盖较新页面的策略。等待正在预取的集时放行下载，防止互等 | `MediaBackgroundGate`、`PlayerActivity`；`MediaBackgroundGateTest`、`PlaybackRecoveryRegressionTest` |
| 非空损坏缓存被反复命中 | 本地容器损坏、非 MP4、缺文件和明确 EOF 等来源错误触发一次失效重试，并保留进度；普通解码/渲染/不支持格式错误不删缓存。通过设备号、inode、长度保护已替换成品，LRU touch 不影响身份 | `CachedPlaybackRecovery`、`VideoCache`、`Mp4Extractor`；`VideoCacheIdentityTest`、`Bvc2ExtractorTest`、`PlaybackRecoveryRegressionTest` |
| 历史入口使用旧总集数，更新后的剧集不可选 | 独立刷新当前剧目录并更新上限、选集和历史；在线播放与下集预取复用目录请求。缓存起播不等待目录网络请求，失败仍可离线播放 | `SeriesCatalog`、`PlayerActivity.applyCatalog`；`SeriesCatalogTest`、`PlaybackRecoveryRegressionTest` |
| 详情分集缺号时，按条数分组截掉尾部剧集 | 使用真实集号建立有内容的分组；启动播放时总上限包含实际最大集号 | `EpisodeGroups.forIndices`、`DetailActivity`、`NewApiClient.detail`；稀疏 32 集点击回归 |
| 榜单续页仅有重复数据或空内容时丢弃有效游标 | 服务端游标有效递增且有 session 时保留；没有新增条目则暂停自动续页，允许点击继续，避免滚动无限请求 | `RankingResponse`、`RankingFragment`；`RankingResponseTest`、`RankingRegressionTest` |
| API 异常丢失根因，无法区分 DNS/TLS/超时 | 保留 cause、HTTP 状态，记录路由、连接/请求/响应/解析阶段、耗时和异常类；日志不拼接含签名 URL 的原始异常文案 | `NewApiClient.send`；`NativeApiClientTest` |

缓存仅在此前成功产生成品后才以 `.mp4` 命中。此次并未用“尺寸探测失败”判定文件损坏，因为受限探测失败不等于视频不可播放。每个播放页面每集最多自动恢复一次，第二次失败继续显示错误，避免下载循环。

## 同步优化

- 榜单使用两个工作线程；正在执行的旧请求可以补自己的缓存，排队请求优先当前选择。最多保留 12 个在途/排队任务，过量时取消最旧非当前任务。
- 榜单按用户最近访问淘汰，目标为最多 24 个页面和 4000 条非当前条目；当前列表和正在续页的页面暂时受保护，单个当前列表仍受现有 offset 10000 上限约束。这是缓存预算，不是进程内存的硬上限。
- 较新请求接受的榜单目录不会被旧响应覆盖；目录移除的榜型和题材会清理缓存及在途任务。刷新失败不改变已有列表的访问顺序。
- 播放模型缺少指定清晰度时，选择不高于目标的最高档；若所有档位都高于目标则取最低可用档。保留 ByteVC2，不按编码过滤资源。
- Release 缺正式签名配置时直接失败；CI 覆盖 `codex/**`。新增本地 `tools/release.py` 和回归测试，检查签名、提交、源码、原生依赖、四项资产，使用方式见 [构建与分发边界](releasing.md)。

本次没有改动原生 TLS、Range、CENC、软解或 EGL 算法，也没有声明网络连接复用或 GPU 性能提升。若后续优化这些部分，应先按现有 `PlaybackDiagnostics` 的首帧耗时、解码初始化、缓冲与丢帧日志建立相同设备和剧集的基线。

## 验证与验收边界

本轮使用 JDK 17 执行：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:lintRelease :app:assembleRelease
python3 -m unittest discover -s tools -p 'test_release.py' -v
python3 tools/release.py check
```

Android 155 项测试中 150 项通过，5 项真实接口测试按默认设置跳过；Debug/Release Lint 均为 0 错误、208 警告，两种 APK 构建成功。新增测试包含真实 MP4 提取器错误分类、文件同长度替换、离线缓存起播、过期历史集数、稀疏选集、两工作线程与优先队列、目录迟到响应、LRU、空页手动继续及网络异常根因。

签名反向验证使用不存在的 `-PhongguoSigningProperties` 覆盖路径，没有移动本机密钥；`assembleRelease` 按预期在 `verifyReleaseSigning` 拒绝。发布工具通过 9 项测试；已独立核验 v0.1.42 四项旧资产，并在临时的干净 v0.1.42 checkout 上完成 package → verify，未发布新版本。

这轮没有连接或安装真机/模拟器，没有重新调用上游接口。后续由用户在 POCO 上验证在线首帧、拖动进度、缓存自动切集、关闭预取后当前集缓存、从历史打开更新剧集及连续切榜。自动化结果不替代设备和真实接口验收。

开发验证阶段曾生成沿用 `0.1.42 / 28` 的本地测试包，未将它作为发布资产。v0.1.43 从已提交源码通过发布工具重建，以 Release 附带的 `SOURCE_REVISION.txt` 和 `SHA256SUMS` 核对最终提交与产物。
