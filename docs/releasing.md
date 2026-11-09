# 构建与分发边界

本仓库保存私有 Android 源码。普通提交和推送只触发 `.github/workflows/build.yml` 的测试、Lint 与 Debug 构建，不创建 Release，不同步配方，不部署服务器。

## 本地构建

在仓库根目录运行，要求 JDK 17 与 Android SDK Platform 35：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease
```

Debug 输出为 `app/build/outputs/apk/debug/app-debug.apk`。Release 输出为 `app/build/outputs/apk/release/app-release.apk`，沿用根目录 `keystore.properties` 和 `keystore/`。缺少正式签名配置时，现有 Gradle 行为会回退 debug 签名，此时不能作为原安装的同签名正式升级包。

正式签名材料只在本机或后续授权配置的 CI Secrets 中保存，私有仓库也不提交。其它机器需要单独配置 Android SDK 和签名材料。

## APK 与配方

自 v0.1.38 起，App 移除在线版本检测、更新弹窗和下载跳转，设置页只显示安装版本。用户从私有 `lonnnnnng/hongguo-app` Release 手动下载 APK；远程配方仍从旧公开仓库的既有四源拉取，历史迁移说明见 [extraction.md](extraction.md)。本仓库不照搬原项目依赖五个平台 Go 程序的统一发布流水线。

`tools/publish-recipe.sh` 仅使用本机私钥生成 `recipes/recipe.json` 与 `.sig`，不上传。这两个文件同时也是签名回归样本。提交到本私有仓库不会被现有匿名客户端自动读取。

只有用户明确要求发布 APK、发布配方或调整分发渠道后，才执行对应动作。私有 Release URL 不能直接代替当前公开渠道；不得通过把 GitHub Token 嵌入客户端解决访问问题。

## v0.1.38 发布方式

- 发布到私有 `hongguo-app` 仓库，包含正式签名 APK、对应源码归档与 SHA-256 清单。
- 版本 `0.1.38` / versionCode `24`，保持 `com.duanju.player` 和原正式签名。
- 新版接口的共享 profile 已经用户确认内置；APK 与对应源码的接收者均可读取该配置，仓库保持私有。
- 发布前运行单测、Debug/Release Lint、Debug/Release 构建，并核对旧版公开 APK 的签名证书。
