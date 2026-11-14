# 对应源码构建与安装

v0.1.44 接入 guoapp 的完整签名与本机设备注册方案，保留原生媒体播放管线；变更见 [v0.1.44 发布记录](docs/release-v0.1.44.md)，开发验收见 [guoapp 迁移记录](docs/guoapp-migration.md)。

本源码包对应 hongguo-app v0.1.44 / versionCode 30 和同名 Release APK。包含本项目的 JNI/Java/Kotlin 层、固定版本完整 librempeg 源码、Mbed TLS 3.6.7 官方源码归档及全部项目补丁。源仓库继续保持私有。

v0.1.43 修复播放、缓存、选集及榜单分页的六项可靠性问题，增加榜单并发与缓存预算、清晰度回退、正式签名门禁及本地发布校验工具。此版本验收范围见 [发布记录](docs/release-v0.1.43.md)。

v0.1.42 增加完整排行榜首页、题材筛选和搜索分页，丰富剧集信息并统一紧凑按钮；保留 v0.1.41 的原生媒体链路及固定依赖。此版本验收范围见 [发布记录](docs/release-v0.1.42.md)。

v0.1.41 将媒体 HTTPS/Range、CENC 解密及 MP4 转封装接入 librempeg，增加当前集共享分段缓存、后台补洞和播放优先调度。HEVC 仍使用 Android 硬解，ByteVC2 仍使用原生软解；不包含针对模拟器的试验性 EGL 重建，也不再依赖 FFmpegKitNext。验收边界见 [发布记录](docs/release-v0.1.41.md)，当前链路见 [原生媒体迁移](docs/librempeg-media-migration.md)。

原始固定 librempeg 保持不修改，构建时在隔离副本应用 `tools/native/patches/`。`vendor/mbedtls-3.6.7.tar.bz2` 供构建离线读取，并由脚本核对固定 SHA-256。源码归档内 `SOURCE_REVISION.txt` 记录本项目及原生依赖版本。

## 环境

- macOS（本次使用 Apple Silicon）或 Linux x86_64 主机
- JDK 17
- Android SDK Platform 35、Build Tools 36.0.0
- Android NDK 28.2.13676358
- Python 3.12+、Git、Make、CMake、pkg-config

配置 `ANDROID_HOME` 指向 Android SDK。Android Studio 安装 SDK Platform 35、Build Tools 36.0.0 和指定 NDK 后，可在 POSIX shell 中运行：

```sh
python3 tools/native/build_bvc2.py --source vendor/librempeg --ndk "$ANDROID_HOME/ndk/28.2.13676358"
python3 tools/native/build_bvc2.py --abi armeabi-v7a --source vendor/librempeg --ndk "$ANDROID_HOME/ndk/28.2.13676358"
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:lintRelease :app:assembleRelease
```

请求环境随 `GuoAppProfile.kt` 维护，设备身份首次联网注册并保存在本机，Gradle 不再打包旧共享 profile。
原生构建脚本检查 librempeg revision、源码工作树、NDK 版本、AGPL 开关、动态符号和库依赖；分别构建后更新 `libs/bvc2/build-manifest.json` 与 `libs/bvc2/build-manifest-armeabi-v7a.json`。APK 同时包含 ARM64 与 ARMv7 库，正常安装不需要 NDK。

## 签名和安装

匹配原安装的覆盖升级需要用户持有原正式签名材料，并在仓库根目录提供 `keystore.properties` 与 `keystore/`。这些文件没有包含在源码包中。自 v0.1.43 起，缺少正式签名材料时直接拒绝 Release 构建；开发者可使用 `assembleDebug` 生成测试包，不能用它覆盖正式签名安装。此前 v0.1.42 已发布源码归档保留当时的构建行为，不据本文倒推历史资产。

安装已签名产物的示例：

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

本源码包中的 `licenses/`、`licenses/librempeg/`、`licenses/mbedtls/`、`licenses/Media3-Apache-2.0.txt` 和 `THIRD_PARTY_NOTICES.md` 保留适用许可证、来源与修改说明。
