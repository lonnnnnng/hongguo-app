# 构建与分发

## 触发规则

只有用户明确要求“发版 / 发布”时，协作者才调用 `.github/workflows/release.yml`。普通提交、推送、标签和 PR 都不启动 Actions。仓库只保留这一条发布工作流，不再有自动检查工作流。

收到发版要求后：

1. 更新源码中的 `versionName`、`versionCode` 和当次发布说明，提交并推送至 `main`。
2. 调用一次 `gh workflow run release.yml --repo lonnnnnng/hongguo-app --ref main`。
3. 等待该次运行完成，核对 Release 的两个 APK 和交付清单。

GitHub 页面上的触发类型是 `workflow_dispatch`：协作者收到发版指令后自动调用，无需用户再点网页按钮。不先本地构建、不另起检查任务、不提前创建标签或 Release。失败时先查看该次日志，避免反复 dispatch 产生多条记录。已有版本会在编译前退出，不覆盖已有 Release。

## 工作流做什么

单个 job 读取运行时最新的 `main`，固定该次检出的提交，并依次：

- 读取源码版本号，准备现有正式签名。
- 恢复 Gradle 缓存，补齐缺少的 Android SDK，沿用 Maven Central 镜像。
- 一次 Gradle 调用编译 `arm64-v8a` 和 `armeabi-v7a` 两个正式 APK。
- 每个 APK 核对一次签名、包名、版本、提交和 ABI，生成两个 APK、`GPL-3.0-only.txt`、`SHA256SUMS`。
- 创建对应版本的 Release 和标签，上传四项交付物；有 `docs/release-vX.Y.Z.md` 时使用该文件，否则生成发布说明。

发布不运行单测、Lint（包括 `lintVitalRelease`）、Debug 构建、联网探针或真机测试，也不生成额外源码归档。APK 正式签名和随包原生库的一致性检查继续保留，避免交付错签名或无法安装的包。Gradle 任务缓存与依赖缓存用于后续发布，首次运行仍需下载依赖和编译；实际耗时以 Actions 为准。

## 一次性签名配置

在仓库 `lonnnnnng/hongguo-app` 的 Actions Secrets 中设置：

| Secret | 内容 |
| --- | --- |
| `HONGGUO_KEYSTORE_BASE64` | 现有正式 keystore 文件的单行 Base64 |
| `HONGGUO_SIGNING_PROPERTIES_BASE64` | 现有 `keystore.properties` 文件的单行 Base64，含 `storePassword`、`keyAlias`、`keyPassword` |

2026-11-20 经用户授权重新生成正式签名，证书 SHA-256 为 `3f731e5d5570cc10b8e6d45e70b6fe0e6a5079a89ac8296d44653e57890d9a4a`，发布工具按此指纹校验。从 v0.1.58 开始使用新签名，已有 v0.1.57 及以前的 Release 保持原签名；安装新签名包需要先卸载旧包。

工作流只覆盖配置里的 `storeFile` 路径，材料写入 runner 临时目录，任务结束删除，不进入源码、缓存或 Release。`GITHUB_TOKEN` 由 Actions 提供，无需配置个人 Token。后续发布复用这套签名，不再重复生成。

两个签名 Secrets 已于 2026-11-20 配置。本机备份保存在被 Git 忽略的 `keystore/hongguo-release-20261120.p12` 和 `keystore.properties`，文件权限为 `600`、目录权限为 `700`。缺签名材料时任务在编译前明确失败，配置状态以仓库 Secrets 为准。

## 开发与本地构建

应用修改时按影响范围完成验证，全量开发检查为：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

仅改文档或发布流程时检查相应部分，发布时不重复开发验证。涉及播放的真机验收仍在开发阶段安排，可按用户明确指示记录暂缺设备的验证范围。

需要 JDK 17、Android SDK Platform 35、Build Tools 36.0.0、Python 3.12+。本地确需复现正式构建时，配置被 Git 忽略的 `keystore.properties` 和 keystore，再运行：

```sh
python3 tools/release.py build
python3 tools/release.py package --output app/build/releases/new-assets
```

`build` 只调用 `:app:assembleRelease -x :app:lintVitalRelease --build-cache`；不清空构建缓存。Gradle 每次刷新 APK 提交信息，不再额外启动 Gradle 强制重跑。`package` 只检查一次最终 APK 并整理资产。`check`、`verify` 和发布工具单测仍可在排查问题时主动运行，不属于常规发布步骤。

Debug 输出为 `app/build/outputs/apk/debug/app-<abi>-debug.apk`，正式包为 `app/build/outputs/apk/release/app-<abi>-release.apk`。可用 `-PhongguoSigningProperties=/path/to/keystore.properties` 指定本地签名配置；没有正式签名材料时只能构建 Debug 包。

## 分发约定

App 包名保持 `com.duanju.player`。设置页和电视设置通过公开 GitHub latest Release API 检查版本，并按设备 ABI 打开 Release APK 下载地址；不携带 GitHub Token 或接口配方。`arm64-v8a` 面向手机，`armeabi-v7a` 面向 32 位投影仪/电视盒子。新签名包无法覆盖 v0.1.57 及以前的安装，需先卸载旧包，卸载会清除本机数据；此后使用本次签名的版本之间可以覆盖升级。

两个 ABI 直接使用仓库中的原生库，只有修改原生源码才重新构建。源码可按 Release tag 从公开仓库取得；v0.1.56 及以前的历史源码归档仍保留，不删除历史资产。原生库重建、设备适配及旧发布细节见 [SOURCE_BUILD.md](../SOURCE_BUILD.md)、[television.md](television.md) 与 [历史发布记录](releases-history.md)。
