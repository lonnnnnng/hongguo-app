# 构建与分发边界

本仓库保存私有 Android 源码。普通提交和推送只触发 `.github/workflows/build.yml` 的测试、Lint 与 Debug 构建，不创建 Release，不部署服务器。

## 本地构建

在仓库根目录运行，要求 JDK 17 与 Android SDK Platform 35：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease
```

Debug 输出为 `app/build/outputs/apk/debug/app-debug.apk`。Release 输出为 `app/build/outputs/apk/release/app-release.apk`，沿用根目录 `keystore.properties` 和 `keystore/`。缺少正式签名配置时，现有 Gradle 行为会回退 debug 签名，此时不能作为原安装的同签名正式升级包。

正式签名材料只在本机或后续授权配置的 CI Secrets 中保存，私有仓库也不提交。其它机器需要单独配置 Android SDK 和签名材料。

## APK 分发与接口维护

自 v0.1.38 起，App 移除在线版本检测、更新弹窗和下载跳转，设置页只显示安装版本。用户从私有 `lonnnnnng/hongguo-app` Release 手动下载 APK。本仓库不照搬原项目依赖五个平台 Go 程序的统一发布流水线。

2026-11-09 工作区进一步移除接口配方：启动和设置页不再请求旧公开渠道，APK 不再打包配方或执行旧配方请求栈。新版接口、签名、重试与媒体协议统一维护在 `core/nativeapi/`，变更后重新构建 APK。内置完整 profile 仍由构建校验并打包。旧版取证资料保留在历史文档中，见 [extraction.md](extraction.md)。

只有用户明确要求发布 APK 或调整分发渠道后，才执行对应动作；不得通过把 GitHub Token 嵌入客户端解决访问问题。

## 当前发布方式

- 发布到私有 `hongguo-app` 仓库，包含正式签名 APK、对应源码归档与 SHA-256 清单。
- 版本 `0.1.42` / versionCode `28`，保持 `com.duanju.player` 和原正式签名；本次变更与验收边界见 [release-v0.1.42.md](release-v0.1.42.md)。
- 新版接口的共享 profile 已经用户确认内置；APK 与对应源码的接收者均可读取该配置，仓库保持私有。
- 发布前运行单测、Debug/Release Lint、Debug/Release 构建，并核对旧版公开 APK 的签名证书。
- 对应源码归档还包含 `vendor/librempeg/` 的固定版本源码及独立 Git 元数据，可直接执行 `python3 tools/native/build_bvc2.py --source vendor/librempeg` 重建。源码包中的 `SOURCE_BUILD.md` 记录构建与安装步骤。
- v0.1.41 原生媒体迁移增加 `vendor/mbedtls-3.6.7.tar.bz2` 和 `tools/native/patches/` 的对应源码交付项；发布归档不得遗漏这两项。原生构建脚本验证 TLS 归档摘要并在隔离副本应用补丁。
