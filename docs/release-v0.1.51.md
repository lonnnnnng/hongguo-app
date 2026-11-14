# v0.1.51 发布记录

- 版本：`0.1.51` / versionCode `37`
- 包名：`com.duanju.player`
- 基线：`0.1.50` / `ea2937a`
- 交付：两个按 ABI 拆分的正式签名 APK

## 变更

- 打包机制改为双包发布：`arm64-v8a` 包面向手机，`armeabi-v7a` 包面向 32 位投影仪/电视盒子；关闭 universal APK，每个包只携带对应架构的 `libhongguo_bvc2.so`。
- `tools/release.py` 与 `tools/test_release.py` 适配双包：分别校验签名、包名版本、单 ABI 原生库、aapt `native-code` 声明、Git 提交与源码摘要，并拒绝同时携带两个 ABI 的 APK。
- 清理历史文档：删除 `docs/api-evidence/`、7 篇 `2026-*` 调查记录、8 篇过时迁移文档与 12 篇逐版本发布记录，合并为 [历史发布记录](releases-history.md)；新增 [接口与签名](api.md)、[技术架构](architecture.md)、[路线图](roadmap.md)。
- 删除 14 个未使用资源与 12 个未使用颜色定义；保留 3 项 Media3 覆盖资源，避免播放器布局回退。
- 重写 `AGENTS.md` 与 `SOURCE_BUILD.md`，后者更正为当前版本，并补充上游参考项目 `Xanerix/guoapp` 的说明。

## 验证

- 单元测试 204 项，0 失败，9 项联网探针默认跳过。
- Debug Lint 0 错误、212 警告；未使用资源从 23 项降至 3 项（均为 Media3 覆盖资源）。
- 发布工具单测 9 项通过；`tools/release.py check` 通过。
- 两个 APK 均通过正式签名校验、包名/版本校验与单 ABI 校验：
  - `hongguo-app-v0.1.51-arm64-v8a.apk`：7,191,891 字节，`native-code: 'arm64-v8a'`
  - `hongguo-app-v0.1.51-armeabi-v7a.apk`：6,881,141 字节，`native-code: 'armeabi-v7a'`
- 两个 APK 都保留 `MainActivity` 与 `TvActivity`（`LEANBACK_LAUNCHER`）入口，功能与包名一致。

## 升级与安装

- 同一正式签名，可直接覆盖 v0.1.50 安装。
- 手机装 `arm64-v8a` 包；32 位投影仪/电视盒子装 `armeabi-v7a` 包。装错架构会提示解析失败或无法安装。

## 边界

- ARM32 ByteVC2 长时间软解性能、发热与内存占用仍未专项压测；投影仪实测为 HEVC 硬解。
- 个别 1080p HEVC 流仍可能触发 `4003`，沿用同集一次自动重试。
- 两个 APK 的 versionCode 相同，暂不满足同时上传 Google Play 的要求；上架前需按 ABI 分配不同 versionCode。
