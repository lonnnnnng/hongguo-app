# 历史 API 测试身份

自 2026-11-12 的 guoapp 方案迁移起，Gradle 不再打包这里的配置，运行时使用本机注册并保存的身份。
当前请求环境在 `GuoAppProfile.kt`，不再支持 `-PhongguoApiProfile` 覆盖正式业务请求。

`native-api-profile.json` 是此前用户确认共享给应用安装者的完整测试 profile，来自
私有 `hongguo-docs/client/profile.json`。它包含 schema=1、32 个字符串设备参数
及 user_agent；不包含历史签名、Cookie、Authorization、媒体地址或内容密钥。

该文件保留供旧签名实验和历史验收对照，不再作为当前客户端有效性的依据。历史 ts/_rticket
与签名不能用于重放。后续研究仍须区分精确输入与单项参数猜测。

仓库保持私有。当前方案见 [guoapp 迁移记录](../../docs/guoapp-migration.md) 与 [接口与签名](../../docs/api.md)，参考实现为 [Xanerix/guoapp](https://github.com/Xanerix/guoapp)。
