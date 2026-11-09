# 新版 API 内置身份

`native-api-profile.json` 是用户确认共享给应用安装者的完整测试 profile，来自
私有 `hongguo-docs/client/profile.json`。它包含 schema=1、32 个字符串设备参数
及 user_agent；不包含历史签名、Cookie、Authorization、媒体地址或内容密钥。

所有构建默认校验并打包这份配置，运行时不混入本机随机 ID。需要替换时整体更新
该文件，或显式传 `-PhongguoApiProfile=/绝对路径/profile.json`。配置不得删字段、
拼接另一套 UA 或携带历史 ts/_rticket；时间戳和签名由应用实时生成。

仓库保持私有。所有 APK 安装者都可以提取该身份；多设备共用与持续有效性依赖上游，
不保证永久可用。验收记录见 `docs/new-api-migration.md`；v0.1.38 发布到私有仓库 Release。
