# 第三方来源声明

`app/src/main/java/com/duanju/player/core/nativeapi/` 中的新版红果签名、CENC
Range 解密和 Media3 DataSource 代码基于 `hongguo-docs` 中声明的 GPL-3.0-only
来源迁移而来，保留原始算法注释。直接来源为 `N3urda/hongguoTV` 提交
`eea73e6a45569a2cbbb9440f7cd5290c459b0b70`，更早来源为 `woshishiq1/drpys`
提交 `22261adfa31435e3b3ef5a730b8a2a75bcaf1715`。分发包含这些派生文件的 APK
时，需要同时提供对应源码、构建脚本、安装信息和 GPL-3.0-only 许可文本。
许可文本位于 [licenses/GPL-3.0-only.txt](licenses/GPL-3.0-only.txt)。

按用户确认，`app/config/native-api-profile.json` 内置来自私有文档仓库的完整测试
profile，所有构建默认随包携带，可通过 `-PhongguoApiProfile=...` 整体替换。
该文件含共享设备关联身份，APK 接收者可读取，仓库保持私有；v0.1.38 发布到私有仓库 Release。
不归档请求签名、Cookie、动态媒体地址或内容密钥。身份与验收边界见
[迁移记录](docs/new-api-migration.md)。

`org.bouncycastle:bcprov-jdk18on:1.79` 按其上游许可随 Gradle 依赖使用，用于
SM3 摘要实现。
