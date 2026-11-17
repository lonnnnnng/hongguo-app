# v0.1.54 发布记录

- 版本：`0.1.54` / versionCode `40`
- 包名：`com.duanju.player`
- 基线：`0.1.53` / versionCode `39`
- 签名：重新生成正式签名，证书 SHA-256 `f50ca2d789c56948d2214114cd8761cd0c3a6c604fb719a45459ec53d92e2ac6`；旧签名安装需先卸载，卸载会清除应用数据
- 交付：两个按 ABI 拆分的正式签名 APK

## 变更

- 播放改用上游 `guoapp-modules/hongguo` 1.0.2 的 V5 链路：`POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1/`，签名头为 `X-Khronos` + `X-Helios` + `X-Medusa` + `X-SS-STUB`。
- 播放 query 使用 `74332` / `7.4.3.32`；body 使用 `mixed_video_id_map` + `dr_scene=player` + `biz_param{video_platform:1024,...}`。
- 设备身份设备级复用同机官方红果 App（`3471634475833546` / `1342981674659067`）；新注册的随机设备号会被播放接口返回 200 空正文。
- 旧 `video_model/v1` 仅在 EMPTY/STRUCTURE 时保留兼容回退。

## 验证

- V5 单测：32 组 hash、4 组 carrier、确定性 Helios/Medusa 与上游逐字节一致。
- 真机：HEVC 1080×1920 首帧渲染成功，71.7 秒视频正常播放。
- 单测、Lint、Debug/Release 构建以本次发布构建输出为准。
