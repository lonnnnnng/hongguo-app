# Android 独立项目迁移记录

> 本文保留 2026-11-08 提取时的基线。后续 v0.1.38 移除在线版本检测，2026-11-09 工作区移除接口配方及其旧请求、签名工具和回归样本；当前分发方式见 [releasing.md](releasing.md)，接口实现见 [new-api-migration.md](new-api-migration.md)。下文的公开渠道和配方文件仅描述迁移当时状态。

- 日期：2026-11-08（北京时间）。
- 原项目：`lonnnnnng/duanju`，`main` 提交 `027ce570238cf27a8c2c9a61056cc677d42c5ac3`。
- 新仓库：`lonnnnnng/hongguo-app`，私有，默认分支 `main`。
- 采用当前源码快照初始化独立 Git 历史；早期提交记录仍在原仓库查询。
- 原项目文件和历史保留，本次未删除旧 Android 工程、修改旧仓库分发资产或部署服务。

## 迁移内容

原 `android/` 的 179 个跟踪文件提升至根目录，保留源码、资源、Gradle wrapper、测试、本地 FFmpeg Maven 仓库。另带入签名配方样本、配方签名/首页探测工具及 Android 相关文档和已脱敏首页接口取证。

```text
app/                 Android 模块、源码与测试
gradle/              Gradle wrapper
libs/                FFmpegKitNext AAR / POM（arm64-v8a）
recipes/             配方和签名，供回归及后续授权分发
tools/               本地签名与真实首页探测工具
docs/                功能说明、历史修复与接口证据
.github/workflows/   测试、Lint、Debug 构建
```

构建与工具路径已移除旧 `android/` 前缀；`RecipeUpdateTest` 从新仓库自己的 `recipes/` 读取签名样本。Gradle 根项目名为 `hongguo-app`，包名、签名公钥、内置配方、业务代码、版本 `0.1.37` / `23` 保持原值。

本机签名目录与配置复制到新工程的 `keystore/`、`keystore.properties`，由 Git 忽略，不推送 GitHub。构建缓存、APK、采集原始私密元数据、SDK 绝对路径配置和 Go/Web 工程未迁入仓库。

## 私有源码与公开分发

| 内容 | 本次处理 |
| --- | --- |
| 源码与 CI | 迁移到私有 `hongguo-app`，CI 只检查和构建 |
| App APK 更新 | 保留 `lonnnnnng/duanju/releases/latest` 和原下载入口 |
| 远程配方 | 保留原 `duanju` 的 Release、代理、raw 与 jsDelivr 四源 |
| 配方信任 | 保留内置 P-256 公钥及签名回归样本 |
| GitHub 凭据 | 不写入 APK；签名配置和私钥不进 Git |
| 正式发版与渠道迁移 | 本次不执行，见 [releasing.md](releasing.md) |

当前客户端以匿名请求检查更新、下载签名配方，未实现私有仓库认证。源码迁移不等于分发渠道迁移，因此保留原公共 URL；向本私有仓库推送源码或签名产物不会更新原公共渠道。后续若需独立发布，应先确定可被客户端访问的分发渠道，再同步调整更新检查与配方来源。

## 文档与证据

[android-app.md](android-app.md) 与根 README 使用新目录布局。`2026-*` 文档和 `api-evidence/` 是从原项目带来的历史记录，路径、设备、请求时间和响应保持当时语义。归档内的 `android/` 路径属于原项目取证基线，正文与 SHA256 清单不因提取工程而改写；这些历史样本不证明当前上游接口仍有效。

## 本地验证

在新目录使用 JDK 17 执行：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon --stacktrace
```

- 构建通过，单元测试 99 项：98 通过、1 项真实接口测试默认跳过，0 失败/错误。
- Debug Lint：0 错误、188 条既有警告；Debug 与 Release APK 均生成。
- 运行时代码、资源、内置配方、FFmpeg 和 wrapper 共 147 项逐项核对：146 项与来源逐字节一致，`PlayerActivity.kt` 仅清理原有一处空白行的行尾空格，业务逻辑未修改。
- 本机 Release APK 与原工程本地 Release APK 的签名证书 SHA256 一致。
- 两份首页归档的 563 个 SHA256 条目全部通过，原始正文未修改。
- 签名文件路径落在新工程内，5 项本机签名文件均被 Git 忽略；代码、工具和测试不依赖旧仓库路径。
- 本次没有请求真实上游接口、安装 APK、进行真机验收或执行发布。

APK SHA256（本机构建产物，被 Git 忽略）：

| 变体 | SHA256 |
| --- | --- |
| Debug | `6dea4afc601f9c040613af6bc2c892add5f34ffb355a565a2667a554b7d7bd39` |
| Release | `955f1696c10cedf32bcd209159a0211cb6f40683dc0da3587c5a9401315f5cc2` |
