# v0.1.56 发布记录

- 版本：`0.1.56` / versionCode `42`
- 包名：`com.duanju.player`
- 基线：`0.1.55` / versionCode `41`
- 签名：沿用 v0.1.54 正式签名（证书 SHA-256 `f50ca2d789c56948d2214114cd8761cd0c3a6c604fb719a45459ec53d92e2ac6`）；v0.1.54 及以上可直接覆盖升级
- 交付：两个按 ABI 拆分的正式签名 APK + 源码包（源码包按 `tools/release.py package` 生成，含 `vendor/librempeg` 固定提交与 `vendor/mbedtls-3.6.7.tar.bz2`）

## 变更

- 修复播放主入口空响应时的恢复路径（`NewApiClient.appMediaPlayback`）：
  - 主入口 `POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1/` 返回 `200 + 空正文` 时，先用**同一身份、同一 body 字节、同一 V5 签名**改走同域批量入口 `/novel/player/multi_video_model/v1/`（`PlaybackEndpointRecoveryTest` 覆盖）。
  - 只有两条 V5 入口都为空才轮换身份，避免入口级故障时做无效注册消耗；每条 lane 仍保留最多 3 次轮换上限。
  - 403/429、业务拒绝、网络错误与结构错误都不触发入口回退，避免掩盖签名或接口错误。
  - 两个入口共用 `parsePlayerModel()`，严格按分集 ID 取模型，保留 480p/720p/1080p 选择、同档备用地址与 ByteVC2 原生软解。
- 诊断日志新增 `route=playback_v5` / `multi_model_v5` 区分，便于区分主入口、V5 批量入口与旧签名兼容入口。
- 版本号升至 `0.1.56` / `42`；`docs/api.md`、`docs/architecture.md` 同步。

## 验证

- `python3 tools/release.py build`：单测、Debug/Release Lint、Debug 与 Release 双 ABI 构建，APK 签名、原生库、Git 提交与 ABI 逐项校验通过。
- `python3 tools/release.py check`：`libs/bvc2` 双 ABI 原生库与 `build-manifest` 摘要一致。
- 联网探针（`PlaybackRecoveryLiveAcceptanceTest`）复现上游行为：主入口空正文时 V5 批量入口返回约 24 KiB 模型，含可分集 ID 与 16 字节内容密钥。
- CI（GitHub Actions `Android 检查与构建`，commit `603a99b`）测试 + Lint + Debug 构建成功。
- 真机：Redmi Note 8 Pro（`wsvwypiz7xwslvl7`, arm64-v8a）覆盖升级到 v0.1.56 后实测：第 1 集走 V5 主入口直接成功，HEVC 经 `c2.mtk.hevc.decoder` 出画；切换第 3 集复现上游空正文，日志依次为 `route=playback_v5 result=error kind=EMPTY` → `fallback target=multi_model_v5` → `route=device_register ok` → `route=multi_model_v5 result=ok bytes=24770`，画面正常，全程无「新版接口返回空正文」弹出。

## 交付物（`app/build/releases/v0.1.56/`，由 `tools/release.py package` 生成）

- `hongguo-app-v0.1.56-arm64-v8a.apk` — `7e5bf21f57f6c96e0e2cf7c9a3b4df48f0bf9373e0d31649e8364f0ec97607f8`
- `hongguo-app-v0.1.56-armeabi-v7a.apk` — `2627ade5e6f7d70eff1ee73c6f4a04c5da0b4b4a9fb6977a4c1c48bfd95e007b`
- `hongguo-app-v0.1.56-source.tar.gz` — `19fac945f9262866663520820f60dcc0d63634f5bf7befb8263b3411bbae24fd`
