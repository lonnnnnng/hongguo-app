# v0.1.72 发布说明

版本 `0.1.72`，versionCode `58`。可从 v0.1.58 及以后的版本直接覆盖升级。

## 播放方向

- 手机普通播放页保持竖屏。
- 点击全屏后进入横屏传感器模式，支持设备自动横屏。
- 进入系统小窗时强制竖屏，返回全屏后恢复横屏模式，退出全屏恢复竖屏。
- 电视和投影仪继续使用横屏播放入口。

## 开发验证

- `PlaybackPipTest` 覆盖全屏、小窗和返回时的方向切换。
- `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 通过。

## 安装

- 手机、平板用 `hongguo-app-v0.1.72-arm64-v8a.apk`。
- 32 位投影仪和电视盒子用 `hongguo-app-v0.1.72-armeabi-v7a.apk`。
