# 对应源码构建与安装

本源码包对应 hongguo-app v0.1.40 / versionCode 26 和同名 Release APK。包含本项目的 BVC2 JNI/Java 层以及固定版本 librempeg 完整源码。源仓库继续保持私有。

v0.1.40 已移除 FFmpegKitNext；缓存尺寸改由现有 MP4 Extractor 读取。BVC2 原生库、JNI 与 Surface 实现保持 v0.1.39 的发布基线，不包含针对模拟器的试验性 EGL 重建。当前链路见 [媒体链路说明](docs/playback-media-pipeline.md)。

## 环境

- macOS（本次使用 Apple Silicon）或 Linux x86_64 主机
- JDK 17
- Android SDK Platform 35、Build Tools 36.0.0
- Android NDK 28.2.13676358
- Python 3、Git、Make

配置 `ANDROID_HOME` 指向 Android SDK。Android Studio 安装 SDK Platform 35、Build Tools 36.0.0 和指定 NDK 后，可在 POSIX shell 中运行：

```sh
python3 tools/native/build_bvc2.py --source vendor/librempeg --ndk "$ANDROID_HOME/ndk/28.2.13676358"
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:lintRelease :app:assembleRelease
```

Gradle 从 `app/config/native-api-profile.json` 校验并打包相同 profile。脚本检查 librempeg revision、源码工作树、NDK 版本、AGPL 开关、动态符号和库依赖；构建完成后更新 `libs/bvc2/build-manifest.json`。正常安装 APK 不需要 NDK。

## 签名和安装

匹配原安装的覆盖升级需要用户持有原正式签名材料，并在仓库根目录提供 `keystore.properties` 与 `keystore/`。这些文件没有包含在源码包中。没有签名材料时 Gradle 会回退到 Debug 签名，只能安装到允许该签名的新测试环境，不能覆盖正式签名安装。

安装已签名产物的示例：

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
```

本源码包中的 `licenses/`、`licenses/librempeg/`、`licenses/Media3-Apache-2.0.txt` 和 `THIRD_PARTY_NOTICES.md` 保留适用许可证、来源与修改说明。
