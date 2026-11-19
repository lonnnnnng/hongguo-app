# v0.1.55 发布记录

- 版本：`0.1.55` / versionCode `41`
- 包名：`com.duanju.player`
- 基线：`0.1.54` / versionCode `40`
- 签名：沿用 v0.1.54 正式签名（证书 SHA-256 `f50ca2d789c56948d2214114cd8761cd0c3a6c604fb719a45459ec53d92e2ac6`）；v0.1.54 及以上可直接覆盖升级
- 交付：两个按 ABI 拆分的正式签名 APK + 源码包（源码包不含签名材料与本地配置）

## 变更

- 设备身份完全对齐上游 guoapp 的自注册方案，移除 v0.1.54 硬编码的官方红果设备号（`3471634475833546` / `1342981674659067`）。
- `GuoAppDevices` 改为主/辅双身份（`schema=2`，`primary`/`helper` 两槽，存于 `guoapp-device-v2`）；旧 `guoapp-device-v1` 单身份自动迁移为主身份。
- 播放取流照搬 guoapp `appMedia` 的三 lane 重试：主身份 → 辅助身份 → 轮换新注册的辅助身份（每 lane 空正文最多轮换 3 次），全部失败才回退兼容播放模型。
- 通用接口（首页/搜索/详情/目录/相关季）改用内部持久化身份，删除从未使用的 `deviceId/installId` 摆设参数及 `DirectClient.identity()`。
- 播放 body 维持 `device_level=3`：本应用支持 H.266（`video/x-bytevc2` 软解），无需像 guoapp 模块 1.0.3 那样降档。

## 验证

- 离线单测（含 GuoAppDevices 双身份、三 lane 轮换、回退链路、冷却语义）全部通过。
- `GuoAppLiveAcceptanceTest` 真实网络全链路（自注册 → 搜索 → 详情 → 播放 → 媒体 Range）通过。
- Redmi Note 8 Pro（wsvwypiz7xwslvl7, arm64-v8a）覆盖升级后实测：首页/榜单加载正常，点播第 1 集进入 `PlayerActivity`，HEVC 走 `c2.mtk.hevc.decoder` 硬解出画面，音频会话建立，全程无「新版接口返回空正文」。

## 交付物（`app/build/releases/v0.1.55/`）

- `hongguo-app-v0.1.55-arm64-v8a.apk` — `b737d0d9f8e0658a009ff0d2844b564ae2bfc200c5e09d143acd24b2232c0bbb`
- `hongguo-app-v0.1.55-armeabi-v7a.apk` — `6c3115276e018808a4cec0bddafda744e36837a9c2c9fcea6d60b7b1a8149f0f`
- `hongguo-app-v0.1.55-source.tar.gz` — `19baf89930c2ff9ae772d9f0d0cccef6abb48dc2210f347441d62dfc3c6bea9f`
