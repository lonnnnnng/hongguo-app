# 对应源码构建与安装

本源码包对应 hongguo-app v0.1.52 / versionCode 38 和同名 Release 的两个 APK：`arm64-v8a` 面向手机，`armeabi-v7a` 面向 32 位投影仪/电视盒子。包含本项目的 JNI/Java/Kotlin 层、固定版本完整 librempeg 源码、Mbed TLS 3.6.7 官方源码归档及全部项目补丁。源仓库继续保持私有。

变更与验收见 [v0.1.52 发布记录](docs/release-v0.1.52.md)，历史版本见 [历史发布记录](docs/releases-history.md)，当前接口与架构见 [接口与签名](docs/api.md)、[技术架构](docs/architecture.md)。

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
原生构建脚本检查 librempeg revision、源码工作树、NDK 版本、AGPL 开关、动态符号和库依赖；分别构建后更新 `libs/bvc2/build-manifest.json` 与 `libs/bvc2/build-manifest-armeabi-v7a.json`。Debug/Release 均按 ABI 输出独立 APK：`app/build/outputs/apk/<variant>/app-arm64-v8a-<variant>.apk` 和 `app-armeabi-v7a-<variant>.apk`，正常安装不需要 NDK。

## 签名和安装

匹配原安装的覆盖升级需要用户持有原正式签名材料，并在仓库根目录提供 `keystore.properties` 与 `keystore/`。这些文件没有包含在源码包中。自 v0.1.43 起，缺少正式签名材料时直接拒绝 Release 构建；开发者可使用 `assembleDebug` 生成测试包，不能用它覆盖正式签名安装。此前 v0.1.42 已发布源码归档保留当时的构建行为，不据本文倒推历史资产。

安装已签名产物的示例：

```sh
adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
```

本源码包中的 `licenses/`、`licenses/librempeg/`、`licenses/mbedtls/`、`licenses/Media3-Apache-2.0.txt` 和 `THIRD_PARTY_NOTICES.md` 保留适用许可证、来源与修改说明。
