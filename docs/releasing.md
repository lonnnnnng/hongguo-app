# 构建与分发边界

本仓库保存私有 Android 源码。普通提交和推送只触发 `.github/workflows/build.yml` 的测试、Lint 与 Debug 构建，不创建 Release，不部署服务器。

## 本地构建

在仓库根目录运行，要求 JDK 17 与 Android SDK Platform 35：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease
```

Debug 和 Release 均按 ABI 拆成两个包：Debug 输出为 `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` 与 `app-armeabi-v7a-debug.apk`；Release 输出为 `app/build/outputs/apk/release/app-arm64-v8a-release.apk` 与 `app-armeabi-v7a-release.apk`。Release 沿用根目录 `keystore.properties` 和 `keystore/`。缺少或不完整的正式签名配置会由 `verifyReleaseSigning` 中止 Release 构建；没有签名材料的开发机使用 `assembleDebug`。可通过 `-PhongguoSigningProperties=/path/to/keystore.properties` 指定本机配置，配置内容不得提交。

正式签名材料只在本机或后续授权配置的 CI Secrets 中保存，私有仓库也不提交。其它机器需要单独配置 Android SDK 和签名材料。

## APK 分发与接口维护

自 v0.1.38 起，App 移除在线版本检测、更新弹窗和下载跳转，设置页只显示安装版本。用户从私有 `lonnnnnng/hongguo-app` Release 手动下载 APK。本仓库不照搬原项目依赖五个平台 Go 程序的统一发布流水线。

2026-11-09 工作区进一步移除接口配方：启动和设置页不再请求旧公开渠道，APK 不再打包配方或执行旧配方请求栈。新版接口、签名、重试与媒体协议统一维护在 `core/nativeapi/`，变更后重新构建 APK。2026-11-12 的 guoapp 迁移改为首次联网注册并保存本机身份，Gradle 不再打包旧共享 profile，见 [guoapp-migration.md](guoapp-migration.md)。旧版取证资料已于 2026-11-14 清理，需要追溯时使用 git 历史。

只有用户明确要求发布 APK 或调整分发渠道后，才执行对应动作；不得通过把 GitHub Token 嵌入客户端解决访问问题。

## 当前发布方式

- 发布到私有 `hongguo-app` 仓库，包含两个架构的正式签名 APK、对应源码归档与 SHA-256 清单。
- 版本 `0.1.56` / versionCode `42`，包名保持 `com.duanju.player`，正式签名已重新生成；`arm64-v8a` 包面向手机，`armeabi-v7a` 包面向 32 位投影仪/电视盒子。v0.1.52 及更早版本需卸载后安装，卸载会清除本机应用数据。电视/投影仪适配边界见 [television.md](television.md) 与 [release-v0.1.53.md](release-v0.1.53.md)。
- 当前版本使用本机注册身份，APK 校验拒绝旧 `assets/native-api-profile.json`；源码中的历史测试 profile 保留研究用途。此前发布版本的内置行为以对应发布记录为准。
- 常规发布前运行单测、Debug Lint、Debug/Release 构建，并核对签名证书。v0.1.50 在 Formovie Olaf 系列投影仪验证电视首页、遥控器播放器和 ARMv7 HEVC/AAC 实际播放；自 v0.1.51 起发布工具分别复核两个单 ABI APK 的签名、原生库、提交和源码资产一致性。
- 对应源码归档还包含 `vendor/librempeg/` 的固定版本源码及独立 Git 元数据，可直接执行 `python3 tools/native/build_bvc2.py --source vendor/librempeg` 重建。源码包中的 `SOURCE_BUILD.md` 记录构建与安装步骤。
- v0.1.41 原生媒体迁移增加 `vendor/mbedtls-3.6.7.tar.bz2` 和 `tools/native/patches/` 的对应源码交付项；发布归档不得遗漏这两项。原生构建脚本验证 TLS 归档摘要并在隔离副本应用补丁。

## 本地发布工具

`tools/release.py` 使用 Python 3.12+、Git 和 Android Build Tools 36.0.0。它只构建、校验及生成本地资产；Git 提交、推送、打标签和 GitHub Release 仍在明确授权发布后执行。CI 对 `main`、`codex/**` 和 PR 执行单测/Lint/Debug 构建及发布工具测试，不携带签名材料。

```sh
# 可在修改过程中检查原生二进制与完整源码清单。
python3 tools/release.py check
python3 -m unittest discover -s tools -p 'test_release.py' -v

# 正式分发准备必须先提交版本及全部源码，工作树（含未跟踪文件）必须干净。
JAVA_HOME=$(/usr/libexec/java_home -v 17) python3 tools/release.py build
python3 tools/release.py package \
  --librempeg-source /path/to/pinned/librempeg \
  --mbedtls-archive /path/to/mbedtls-3.6.7.tar.bz2 \
  --output app/build/releases/new-assets
python3 tools/release.py verify --assets app/build/releases/new-assets
```

`build` 刷新 APK 的 Git 元数据并执行单测、Debug/Release Lint 与构建，随后分别校验两个 ABI 的 APK。`package` 要求输出目录不存在，仅输出两个 APK、对应源码 tar.gz、GPL 和 SHA256SUMS 五项；说明文件和本地日志放在另一个目录。v0.1.53 正式证书 SHA-256 固定为 `499ff8ee58c1bc8eefe59eeeb970ef941691d2517e4ea5264cb56f2453cc0b6a`，包名、版本、Git 提交、单 ABI 原生库和 aapt 声明的 `native-code` 都与源码逐项核验，并检查 APK 不含旧共享设备身份。

项目源码通过 `git archive` 取自提交；librempeg 仅封装固定提交及完整 tree 对象，生成可离线构建的独立浅库，不复制原 checkout 的 hooks、reflog 和本机配置。校验会拒绝路径穿越、链接、签名材料、本机配置、重复归档条目、额外资产和摘要不匹配。本机运行产生的设备身份、签名、媒体地址和内容密钥不进入源码归档。`verify` 需要当前仓库仍能读取资产所指的项目提交，以逐文件核对源码；APK 签名验证不需要私钥。此流程验证内容与来源一致，不承诺 APK 或压缩归档逐字节可重复。
