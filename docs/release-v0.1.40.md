# v0.1.40 发布记录

- 日期：2026-11-10（北京时间）；私有仓库 `lonnnnnng/hongguo-app`。
- 版本：`0.1.40 / 26`，包名 `com.duanju.player`，沿用原正式签名。

## 变更

- 移除 FFmpegKitNext 9.0.2、随仓库提供的 AAR/POM、本地 Maven 仓库配置及 R8 规则。
- 缓存视频宽高改由项目 MP4 Extractor 的元数据模式读取；不加载视频样本或解码器，并处理旋转角和像素比例。
- 缓存尺寸探测限制读取上限与索引 atom 大小；损坏或不支持的缓存返回空值，播放器视频尺寸回调继续兜底。
- 保持 Range/CENC、下一集完整预取、Media3 播放及原 BVC2 解码/Surface 实现。

## 构建验证

- 85 项单测通过。
- Debug/Release Lint 均 0 错误，195 条警告。
- Debug 与 Release 构建成功；Release APK 为 6,209,048 字节，哈希见 Release `SHA256SUMS`。
- APK 保留原共享 API profile 和 BVC2 native library；无 FFmpegKit 类或动态库。APK 与 v0.1.39 使用相同正式签名证书。

## 验收

用户将在真机上验收本版本。Hongguo_Release_API35 上的 BVC2 EGL 表现与手机结果不一致；本版本不改动 native renderer，真机结果以用户本次复测为准。

Release 附正式签名 APK、对应源码归档、GPL 许可与 SHA256SUMS。源码仓库及 Release 保持私有。
