# v0.1.62 发布说明

- 版本：`0.1.62` / versionCode `48`
- 包名：`com.duanju.player`
- 基线：`0.1.61` / versionCode `47`

## 变更

- 设置页和电视设置页支持在线检查 GitHub 最新 Release，展示版本说明，并按当前设备 ABI 打开 APK 下载链接。
- 移除缓存上限配置、逐集存储预算和 LRU 自动清理；保留播放缓存占用查看与用户主动清理。
- 仓库转为公开；正式签名材料仍不进入 Git 历史或 Release。

## 安装

沿用 v0.1.58 起的正式签名，v0.1.61 可直接覆盖升级。

- 手机、平板：`hongguo-app-v0.1.62-arm64-v8a.apk`
- 32 位投影仪、电视盒子：`hongguo-app-v0.1.62-armeabi-v7a.apk`
- 附带 `GPL-3.0-only.txt` 与 `SHA256SUMS`。

## 开发验证

开发检查：238 项测试，0 失败、10 项联网探针默认跳过；Debug Lint 与双 ABI Debug 构建通过。真实 GitHub latest Release API 匿名访问及双 ABI APK 清单检查通过。
