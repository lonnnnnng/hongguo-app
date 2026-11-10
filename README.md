# hongguo-app

红果短剧 Android 客户端，源码仓库 `lonnnnnng/hongguo-app` 保持私有。应用直接调用红果新版接口，不依赖自建服务，包名为 `com.duanju.player`，当前版本为 `0.1.41` / versionCode `27`。

新版首页、搜索、详情、播放和热播榜由 `NewApiClient` 实现；剧集系列关系使用官方接口，不再抓取网页。构建会校验并内置完整 API profile。当前集使用 Range 在线读取，下集可完整解密并落盘预取，继续使用现有缓存管理。

v0.1.39 支持 ByteVC2 软件解码，与 HEVC 硬解共存；在线播放和本地预取文件使用同一套 MP4 提取器。POCO 真机验收见 [发布记录](docs/release-v0.1.39.md)。

v0.1.41 将媒体网络、解密和缓存转封装迁入 librempeg，增加当前集边播边缓存、拖动后补齐缺口和播放优先调度；当前集缓存与下集预取开关独立。保留严格证书验证、HEVC 硬解和 ByteVC2 软解。变更和真机验收边界见 [发布记录](docs/release-v0.1.41.md)。

Range/CENC 解密、缓存 MP4 元数据探测和 librempeg 的职责、实现及维护注意点见 [媒体链路说明](docs/playback-media-pipeline.md)。

App 已移除在线版本检测和接口配方。接口路径、签名与媒体协议随 APK 维护；设置页显示安装版本，APK 从私有 GitHub Release 手动获取。发布与构建边界见 [docs/releasing.md](docs/releasing.md)，接口、身份和播放验收记录见 [docs/new-api-migration.md](docs/new-api-migration.md)。

## 构建

需要 JDK 17 和 Android SDK Platform 35：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease
```

Debug APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`，Release APK 输出到 `app/build/outputs/apk/release/app-release.apk`。正式升级包需要本机配置原签名材料；私钥和账号凭据不得提交。

## 历史记录

旧客户端的接口配方、签名与上游请求证据保留在 `docs/2026-*`、`docs/api-evidence/` 等历史资料中，不代表当前运行链路。提取时状态见 [docs/extraction.md](docs/extraction.md)，旧安卓实现说明见 [docs/android-app.md](docs/android-app.md)。
