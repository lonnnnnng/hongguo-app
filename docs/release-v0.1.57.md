# v0.1.57 发布记录

- 版本：`0.1.57` / versionCode `43`
- 包名：`com.duanju.player`
- 基线：`0.1.56` / versionCode `42`
- 签名：沿用 v0.1.54 正式签名（证书 SHA-256 `f50ca2d789c56948d2214114cd8761cd0c3a6c604fb719a45459ec53d92e2ac6`）；v0.1.54 及以上可直接覆盖升级
- 交付：两个按 ABI 拆分的正式签名 APK + `GPL-3.0-only.txt` + `SHA256SUMS`（源码归档不再随 Release 发布）

## 变更

- 发布交付物瘦身（`tools/release.py`）：`package` 只产出两个 APK、GPL 许可证文本和 `SHA256SUMS` 四项，不再生成和校验 50 MB 以上的源码 `tar.gz`。
  - 移除 `safe_member` / `unpack` / `stage_librempeg` 及 `tarfile`、`io`、`configparser`、`PurePosixPath` 依赖；`package` 不再需要 `--librempeg-source` 与 `--mbedtls-archive`。
  - `verify_assets` 改为在当前工作树逐 blob 核对 APK 内 `META-INF/version-control-info.textproto` 的提交，不解包归档、不依赖 `vendor/`；交付目录里若残留 `-source.tar.gz` 会直接拒绝。
  - 打包耗时从数分钟（`git archive` + librempeg 浅库 + Mbed TLS 归档）降到 1 秒（含 apksigner/aapt 校验与摘要重算）。
- 应用侧行为与 v0.1.56 一致（播放主入口空响应时回退 V5 批量入口的修复保持不变）；本次只升版本号以便产出新资产。

## 验证

- `python3 -m unittest discover -s tools -p 'test_release.py' -v`：8 项通过（含新增的「交付目录带源码归档必须拒绝」用例）。
- `python3 tools/release.py check`：`libs/bvc2` 双 ABI 原生库与 `build-manifest` 摘要一致。
- `python3 tools/release.py build`：单测、Debug/Release Lint、Debug 与 Release 双 ABI 构建，APK 签名、原生库、Git 提交与 ABI 逐项校验通过。
- `python3 tools/release.py package` / `verify`：四项资产生成并通过校验。

## 交付物（`app/build/releases/v0.1.57/`，由 `tools/release.py package` 生成）

- `hongguo-app-v0.1.57-arm64-v8a.apk` — `181a54c406420dc03224a312bac4ee24b2ef32f8da02f72820d3437e655a67f9`
- `hongguo-app-v0.1.57-armeabi-v7a.apk` — `7f83343558ae6305cef612d2e175f9fbd53d89a89b3baa4e982834f4a714ba77`
- `GPL-3.0-only.txt` — `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`
