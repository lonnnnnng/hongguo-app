# hongguo-app

红果短剧 Android 客户端，源码仓库 `lonnnnnng/hongguo-app` 保持私有。应用直接调用红果新版接口，不依赖自建服务，包名为 `com.duanju.player`，当前版本为 `0.1.45` / versionCode `31`。

首页现为完整排行榜，顶部保留搜索入口。分类和榜型来自新版接口的目录，目前支持7类、33个入口；搜索、详情和播放继续使用 `NewApiClient`，剧集系列关系使用官方接口。当前请求已接入 guoapp 的完整签名与本机设备注册方案，设备身份首次联网注册并保存，APK 不再打包旧共享 profile。当前集使用 Range 在线读取并缓存，下集可完整解密并落盘预取。排行榜改造与验收边界见 [排行榜首页](docs/ranking-home.md)。

详情和播放页会自动展示该剧的全部季度，季卡片显示集数与上线时间；本季最后一集播完且“自动连播”开启时，自动切到下一季第 1 集。上线时间取网页详情 `first_visible_time`，与参考项目一致。系列接口、跨季规则和真机验证见 [guoapp 迁移记录](docs/guoapp-migration.md)。

v0.1.45 新增系列多季自动展示、每季上线时间与跨季自动接续。变更与真机验收见 [v0.1.45 发布记录](docs/release-v0.1.45.md)。

v0.1.44 接入 guoapp 请求方案，开发阶段已通过 Kotlin 真实接口闭环与 Redmi Note 8 Pro 播放验收；播放器状态第一行以“当前第 N 集”开头，进度放在最后。新增解码失败的一次自动重试，保留位置和缓存。变更见 [v0.1.44 发布记录](docs/release-v0.1.44.md)，来源、实现范围及异常记录见 [guoapp 迁移记录](docs/guoapp-migration.md)。

搜索支持连续分页、失败重试与按系列去重，并显示评分、题材、热度、更新状态、推荐信息和剧情简介。字段来自搜索响应，不额外逐条请求详情；分页与验收边界见 [搜索分页说明](docs/search-pagination.md)。

v0.1.43 修复播放失败后的下载调度、损坏缓存恢复、历史剧集更新、稀疏选集、榜单续页及接口错误诊断，并优化切榜并发、内存缓存与清晰度回退。变更和验收边界见 [v0.1.43](docs/release-v0.1.43.md)。

v0.1.42 新增完整排行榜首页及右侧固定题材筛选，完善搜索、榜单和详情信息，统一详情与播放页的紧凑按钮。分类和筛选切换复用已加载数据；中文筛选目录见 [题材筛选](docs/ranking-filters.md)，发布与验证记录见 [v0.1.42](docs/release-v0.1.42.md)。

v0.1.39 支持 ByteVC2 软件解码，与 HEVC 硬解共存；在线播放和本地预取文件使用同一套 MP4 提取器。POCO 真机验收见 [发布记录](docs/release-v0.1.39.md)。

v0.1.41 将媒体网络、解密和缓存转封装迁入 librempeg，增加当前集边播边缓存、拖动后补齐缺口和播放优先调度；当前集缓存与下集预取开关独立。保留严格证书验证、HEVC 硬解和 ByteVC2 软解。变更和真机验收边界见 [发布记录](docs/release-v0.1.41.md)。

Range/CENC 解密、缓存 MP4 元数据探测和 librempeg 的职责、实现及维护注意点见 [媒体链路说明](docs/playback-media-pipeline.md)。

App 已移除在线版本检测和接口配方。接口路径、签名与媒体协议随 APK 维护；设置页显示安装版本，APK 从私有 GitHub Release 手动获取。发布与构建边界见 [docs/releasing.md](docs/releasing.md)，当前接口、身份和播放验收见 [guoapp 迁移记录](docs/guoapp-migration.md)，旧方案见 [历史 API 迁移](docs/new-api-migration.md)。

## 构建

需要 JDK 17 和 Android SDK Platform 35：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease
```

Debug APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`，Release APK 输出到 `app/build/outputs/apk/release/app-release.apk`。正式升级包需要本机配置原签名材料；私钥和账号凭据不得提交。

## 历史记录

旧客户端的接口配方、签名与上游请求证据保留在 `docs/2026-*`、`docs/api-evidence/` 等历史资料中，不代表当前运行链路。提取时状态见 [docs/extraction.md](docs/extraction.md)，旧安卓实现说明见 [docs/android-app.md](docs/android-app.md)。
