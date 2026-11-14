# 项目协作规则

## 项目

- Android 独立项目，包名 `com.duanju.player`，仓库 `lonnnnnng/hongguo-app` 必须保持私有。
- Gradle 工程在根目录，源码 `app/src/main`，测试 `app/src/test`，原生构建脚本 `tools/native/`，发布脚本 `tools/release.py`。
- 同时维护手机与电视两个入口（`MainActivity`、`TvActivity`）；发布按 ABI 分两个包（`arm64-v8a` 给手机、`armeabi-v7a` 给 32 位投影仪），改动播放或构建配置时不得单边破坏。

## 构建与验证

- 修改后运行 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；提交前 Lint 必须 0 错误。
- 普通测试默认跳过真实接口探针；涉及接口、签名或播放链路的改动需补真机验证，并在提交说明中写明验证范围。
- 版本号、versionCode 与 `libs/bvc2/build-manifest*.json` 随发布维护，不手工跳号。

## 代码与提交

- Git 提交说明使用中文；业务关键逻辑用中文注释解释原因，注释作者为 `long`。
- 保留用户已有改动，不执行破坏性 Git 操作或未经授权的清理；提交前检查 `git status` 与 `git diff`。
- `keystore.properties`、`keystore/`、私钥和账号凭据不得提交，即使仓库为私有。

## 发布与分发

- 仅在用户明确要求时发版；普通推送的 CI 只做检查和构建，不创建 Release 或部署。
- App 不包含在线版本检测与接口配方，APK 从私有仓库 Release 手动下载，不在 App 中嵌入 GitHub Token。流程见 `docs/releasing.md`。
- 改包名、换签名或发布新版本需明确授权。

## 接口基线

- 接口路径、参数、签名与设备注册的参考实现为 `https://github.com/Xanerix/guoapp`，基线提交 `62fb9d4e778e2f44c6ac64da7368921630b2dc5f`；细节见 `docs/api.md`，来源与许可见 `THIRD_PARTY_NOTICES.md`。
- 调整接口层前先对照上游当前实现，改完同步更新文档并补真机验收；不要按旧文档或旧结论推断当前行为。

## 文档

- 文档索引以 `README.md` 为准：接口 `docs/api.md`、架构 `docs/architecture.md`、路线图 `docs/roadmap.md`、历史发布 `docs/releases-history.md`。
- 旧接口取证与配方时代的文档已于 2026-11-14 清理，需要追溯时使用 git 历史。
- 不新增一次性调查记录；阶段性结论并入上述常青文档，或写入当次发布记录 `docs/release-vX.Y.Z.md`。
