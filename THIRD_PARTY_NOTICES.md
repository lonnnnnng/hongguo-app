# 第三方来源声明

`app/src/main/java/com/duanju/player/core/nativeapi/` 中的新版红果签名、CENC
Range 解密和 Media3 DataSource 代码基于 `hongguo-docs` 中声明的 GPL-3.0-only
来源迁移而来，保留原始算法注释。直接来源为 `N3urda/hongguoTV` 提交
`eea73e6a45569a2cbbb9440f7cd5290c459b0b70`，更早来源为 `woshishiq1/drpys`
提交 `22261adfa31435e3b3ef5a730b8a2a75bcaf1715`。分发包含这些派生文件的 APK
时，需要同时提供对应源码、构建脚本、安装信息和 GPL-3.0-only 许可文本。
许可文本位于 [licenses/GPL-3.0-only.txt](licenses/GPL-3.0-only.txt)。

`GuoAppSigner.kt`、`GuoAppProfile.kt`、`GuoAppDevices.kt`、`GuoAppPlayback.kt`
以及 `NewApiClient.kt` 中的注册、单剧详情和取流流程，移植或适配自
`Xanerix/guoapp` 提交 `62fb9d4e778e2f44c6ac64da7368921630b2dc5f`：
`native/sources/provider_hongguo_player_sign.go`、`provider_hongguo_comment_sign.go`
（SM3/填充与签名对照）、`provider_hongguo_app.go`、`provider_hongguo_device.go`、
`provider_hongguo_detail.go`、`provider_hongguo_search.go`、`provider_hongguo_catalog.go`
与 `provider_hongguo_native_media.go`。上游以 GPLv3 发布，改编文件使用 GPL-3.0-only；
保留上述来源与对应许可文本。来源：<https://github.com/Xanerix/guoapp>。

系列多季的展示、跨季接续和上线时间字段适配参考同一上游仓库提交
`0f587ed7ca57f0f8c5d7f75485cac5842c180aa5`（`SeasonProvider`/`seasons`、详情页系列条与
播放会话接续）及公开站源 `provider_detail_metadata.go`、`provider_sort_metadata.go`
中的 `seriesDetail.first_visible_time` 读取方式，同样按 GPL-3.0-only 改编。

本次改编将 Go 请求/签名逻辑接入 Kotlin，继续使用本工程的 Media3/librempeg 播放管线，
不依赖外部签名服务。设备身份首次联网注册并保存在本机，不再打包
`app/config/native-api-profile.json`；该文件仅保留历史研究用途。
不归档请求签名、Cookie、动态媒体地址或内容密钥。当前身份和验收边界见
[guoapp 迁移记录](docs/guoapp-migration.md)，旧基线见 [历史记录](docs/new-api-migration.md)。

`org.bouncycastle:bcprov-jdk18on:1.79` 按其上游许可随 Gradle 依赖使用，用于
SM3 摘要实现。

`app/src/main/java/com/duanju/player/playback/mp4/` 来自 AndroidX Media3 1.4.1
提交 `c35a9d62baec57118ea898e271ac66819399649b` 的 MP4 提取器，保留 Apache-2.0
版权头；许可见 `licenses/Media3-Apache-2.0.txt`。修改包括独立包名、不稳定 API 声明，
以及 `bvc2` sample entry 到 `video/x-bytevc2` 的映射；BVC2 包保持原始 NAL 长度前缀。
缓存尺寸探测增加仅元数据模式、索引大小/边界校验和数据块 seek 跳过，不改变默认样本提取路径。

`libs/bvc2/arm64-v8a/libhongguo_bvc2.so` 静态包含 librempeg
`e375cbb14fc3ba0ce86703465b441b891270d599` 的 BVC2/VVC 解码、avutil 与像素转换代码。
来源：https://github.com/librempeg/librempeg 。上游 GPLv3+ 文本及许可说明位于
`licenses/librempeg/`；本项目 JNI 桥按 GPL-3.0-only 提供。
构建关闭 AGPL 组件，不打包 ffmpeg 命令行程序。私有 Release 源码归档提供与 APK
对应的固定版本完整 librempeg 源码、Git revision、NDK 构建入口及安装说明。
版本、配置和 SHA-256 见
`libs/bvc2/build-manifest.json`，对应 JNI 源码见 `app/src/main/cpp/`，重建脚本为
`tools/native/build_bvc2.py`。分发时须同时提供固定版本上游源码、JNI/Java 源码、
构建脚本及原有许可信息；不能仅提供下载链接代替对应源码交付。

`app/src/main/cpp/media_session.cpp` 中 spade_a 派生由上述 Kotlin 实现移植，保留相同来源。
v0.1.41 网络/CENC 链路使用同一固定版 librempeg 和 `tools/native/patches/` 的项目补丁；
启用 libavformat HTTP、MOV/CENC 和 MP4 muxer，并合入同一个 APK 原生库。

TLS 后端为 Mbed TLS 3.6.7，选择 Apache-2.0 许可，保留上游双许可原文于
`licenses/mbedtls/LICENSE`。官方来源为
https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.7 ，源码包 SHA-256 为
`a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6`。
构建入口 `tools/native/build_tls.py` 校验此摘要。正式集成分发时须把对应 Mbed TLS
源码、librempeg 原始源码、项目补丁和构建说明一并加入对应源码包。
