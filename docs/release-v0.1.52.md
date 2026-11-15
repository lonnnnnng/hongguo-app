# v0.1.52 发布记录

- 版本：`0.1.52` / versionCode `38`
- 包名：`com.duanju.player`
- 基线：`0.1.51` / `bcdf947`
- 交付：两个按 ABI 拆分的正式签名 APK

## 变更

- 新增搜索联想：解析公开接口 `incent_resource/suggestion`，只保留短剧、热搜、题材、演员四类词条，去重、折叠空白并限制 10 条。
- 手机端搜索页：输入 250ms 防抖后展示覆盖列表，带类型标签；点击词条填入并直接搜索，提交或清空即隐藏，请求失败静默不打断正式搜索。
- 电视端搜索页：输入框下方展示横向词条条，方向键移动到词条、确认键填入并发起搜索；与手机端共用解析、超时与上限。
- 联想请求独立取消与代际校验，改词、切页、退出时不会回填过期结果。
- 新增 `SearchSuggestionsTest`、`SearchSuggestionRegressionTest`、`TvSuggestionRegressionTest`。

## 验证

- 单元测试 213 项，0 失败，9 项联网探针默认跳过。
- Debug Lint 0 错误、216 警告。
- 手机端真机：POCO F2 Pro 输入 `3d` 弹出 10 条带类型标签联想，点击首条自动填入并出结果，面板收起。
- 电视端真机：同一设备横屏运行 `TvActivity`，输入 `3d` 出现 5 条联想，方向键下移选中词条，确认键填入并发起搜索，联想条收起。中文无法通过 `adb shell input text` 注入，真机使用 ASCII 关键词，手动中文路径由 Robolectric 用例覆盖。
- 两个 APK 均通过正式签名、包名/版本与单 ABI 校验；发布资产为两个 APK、源码归档、GPL 文本与 `SHA256SUMS`。

## 升级与安装

- 同一正式签名，可直接覆盖 v0.1.51 安装。
- 手机装 `arm64-v8a` 包；32 位投影仪/电视盒子装 `armeabi-v7a` 包。

## 边界

- ARM32 ByteVC2 长时间软解性能、发热与内存占用仍未专项压测。
- 个别 1080p HEVC 流仍可能触发 `4003`，沿用同集一次自动重试。
- 两个 APK 的 versionCode 相同，暂不满足同时上传 Google Play 的要求；上架前需按 ABI 分配不同 versionCode。
