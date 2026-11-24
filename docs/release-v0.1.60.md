# v0.1.60 发布说明

- 版本：`0.1.60` / versionCode `46`
- 包名：`com.duanju.player`
- 基线：`0.1.59` / versionCode `45`

## 变更

- 播放优先使用 api5 B 域的 `video_tab` V5 接口，旧 player V5 入口作为兼容回退，恢复手机和电视播放模型获取。
- 修复媒体 CDN 返回 HTTP 302 时 Range 请求失败的问题：最多跟随 5 次 HTTPS 跳转，拒绝 HTTPS 降级到 HTTP。
- 清晰度、CENC 解密、备用媒体地址及设备恢复流程保持共用。

## 安装

沿用 v0.1.58 的正式签名，可直接覆盖升级。v0.1.57 及以前的安装仍需先卸载再安装，卸载会清除本机历史、设置和缓存。

- 手机、平板：`hongguo-app-v0.1.60-arm64-v8a.apk`
- 32 位投影仪、电视盒子：`hongguo-app-v0.1.60-armeabi-v7a.apk`
- 附带 `GPL-3.0-only.txt` 与 `SHA256SUMS`。

## 开发验证

- `:app:testDebugUnitTest`：240 项，0 失败，10 项默认跳过的联网探针；Debug Lint 通过，两个 ABI 的 Debug APK 构建通过。
- 联网取流验收：3 部剧各取首/中/末集，共 9 集均返回 1080p；每集开头和中段 Range/CENC 解密成功，三部首集完整下载后均通过 FFmpeg 音视频解码，720p 请求也返回 720p。
- 当前没有可连接的安卓手机或电视设备，因此未进行真机播放器出画和遥控器验收；联网 Range/CENC 验收运行在主机 JVM。
