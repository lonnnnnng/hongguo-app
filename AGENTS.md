# 项目协作规则

- 本仓库为 Android 独立项目，GitHub 仓库是 `lonnnnnng/hongguo-app`，必须保持私有。
- Gradle 工程位于根目录；主要源码为 `app/src/main`，测试为 `app/src/test`。
- 修改后运行 `./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；普通测试默认跳过真实接口验收。
- Git 提交说明使用中文；业务关键逻辑用中文注释解释原因，注释作者为 `long`。
- 保留用户已有改动，不执行破坏性 Git 操作或未经授权的清理。
- `keystore.properties`、`keystore/`、私钥和账号凭据均不得提交，即使仓库为私有。
- 保持 `com.duanju.player` 与既有签名身份；改包名、换签名或发布新版本需明确授权。
- 仅在用户明确要求发布时执行发版；普通推送的 CI 只做检查和构建，不创建 Release、更新公开配方或部署。
- App 当前仍使用原仓库 `lonnnnnng/duanju` 的公开更新与配方渠道；不能将这些地址机械替换为本私有仓库，也不能在 App 中嵌入 GitHub Token。边界见 `docs/extraction.md` 和 `docs/releasing.md`。
- `docs/2026-*` 与 `docs/api-evidence/` 保留原项目历史记录，其中 `android/` 路径和实测时间是当时基线；不要篡改原始响应或据此假定上游接口当前仍可用。
