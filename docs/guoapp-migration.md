# guoapp 请求方案迁移与验收

参考项目：[Xanerix/guoapp](https://github.com/Xanerix/guoapp)，基线提交 `62fb9d4e778e2f44c6ac64da7368921630b2dc5f`。当前接口文档见 [接口与签名](api.md)，第三方来源与许可见 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。

日期：2026-11-12。作者：long。下列开发验收使用 `0.1.43` / versionCode `29` 的 Debug 包，包名 `com.duanju.player`；这些改动纳入 v0.1.44 / 30 正式发布，见 [历史发布记录](releases-history.md)。

本轮已将公开历史 guoapp 的完整签名、设备注册和 App 取流流程移植到 Kotlin，并完成真实接口验证及 Redmi Note 8 Pro 的画面、缓存与连播验收。播放继续使用本工程的 Media3/librempeg 管线。

## 来源与范围

上游为 [Xanerix/guoapp](https://github.com/Xanerix/guoapp)，固定提交 `62fb9d4e778e2f44c6ac64da7368921630b2dc5f`。这是站源迁出到私有仓库前的公开快照；调研时公开 main 为 `0b4833114f9c74a6669705f6c6051fbcfff73c6f`，不包含相同完整站源。不能把本次移植认作上游最新私有实现。

来源文件包括 `native/sources/` 下的 `provider_hongguo_player_sign.go`、`provider_hongguo_comment_sign.go`、`provider_hongguo_app.go`、`provider_hongguo_device.go`、`provider_hongguo_detail.go`、`provider_hongguo_native_media.go`、`provider_hongguo_search.go` 和 `provider_hongguo_catalog.go`。许可证与改编说明见 [第三方声明](../THIRD_PARTY_NOTICES.md)。

| 模块 | 本工程实现 | 当前行为 |
| --- | --- | --- |
| 环境与编码 | `GuoAppProfile.kt` | 固定 App 73532、aid 8662、UA；query 键排序并对齐 Go URL 编码 |
| 完整签名 | `GuoAppSigner.kt` | Gorgon、Argus、Ladon、Khronos、请求时间及精确 body MD5 |
| 身份管理 | `GuoAppDevices.kt`、`NewApiClient.configure` | 首次后台请求注册、并发合并、保存成功后发布身份 |
| 业务接口 | `NewApiClient.kt`、`SearchModels.kt` | 搜索、单剧详情、播放模型、目录、榜单、相关季 |
| 模型适配 | `GuoAppPlayback.kt` | 对象/JSON/Base64 模型、清晰度和编码选择、主备地址及 spade |
| 播放界面 | `PlayerActivity.kt` | 当前集提示、进度末置、一次解码重试及 seek 日志 |

生产请求不再使用 `NativeSigner.kt` 中的旧签名实验。旧 `NativeApiProfile.kt`、`app/config/native-api-profile.json` 和历史探针保留研究用途；APK 不含旧共享 profile。此次没有引入 Go/JNI 签名构建依赖。

## 请求与身份

注册向 `https://log.snssdk.com/service/2/device_register/` 发送普通 JSON，读取服务端返回的非零 `device_id` 和 `iid`。参数环境在源码内维护，注册时生成独立随机标识；主/辅双身份以 `schema=2` JSON 写入应用私有 `guoapp-device-v2` SharedPreferences 的 `identity` 项，后续启动复用（旧 `guoapp-device-v1` 单身份格式自动迁移为主身份）。

业务请求发送至 `https://api5-normal-sinfonlineb.fqnovel.com`。签名和网络发送使用同一份最终 query 与 body 字节，排队等到请求名额后再实时签名。POST 的 `X-SS-STUB` 是实际正文的大写 MD5。该方案成功请求没有发送 Medusa/Helios。

相邻请求起始时间至少间隔 300ms。只有空正文响应会轮换设备重试（每条 lane 最多 3 次），取流按 guoapp `appMedia` 的三 lane 顺序：主身份 → 辅助身份 → 轮换后的辅助身份，全部失败才进入兼容播放模型。业务错误保留原身份。此策略不意味着空正文必然由设备注册失效导致。

| 业务 | 路径及主要参数 |
| --- | --- |
| 搜索 | `/reading/bookapi/search/tab/v/`，`tab_type=29`，每页 10 条，保留 search_id/passback |
| 详情 | POST `/novel/player/video_detail/v1/`，body 为 series_id |
| 播放模型 | POST `/novel/player/video_model/v1/`，video_id、content_type、video_platform=3 |
| 目录 | POST `/reading/distribution/category/landpage/v/`，limit=54，offset/session_id |
| 榜单 | `/reading/bookapi/bookmall/cell/change/v/`，沿用榜单及筛选解析 |
| 相关季 | `/reading/bookapi/plan/v/`，沿用服务端关联关系 |

详情保留真实 `vid_index`，允许缺集；拒绝重复 vid、重复/非正集号、跨剧分集和缺失 vid。选集按真实集号查找，缺集明确失败，避免错播后续集。模型优先选择不高于目标的最高画质，同档按 H.264、HEVC、BVC2 排序；URL 与密钥来自同一候选。

## 构建与自动验证

使用 JDK 17，在仓库根目录运行：

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
python3 -m unittest discover -s tools -p test_release.py
python3 tools/release.py check
```

新增签名测试与上游 Go 输出对照，无 body 和有 body 两组完整签名逐字节一致，覆盖 query 特殊字符、固定 nonce、时间及正文 MD5。身份测试覆盖并发、持久化、保存失败和取消；模型/接口测试覆盖解析、身份隔离、有界重试与稀疏分集。

新增解码恢复回归覆盖原位置续播、保留缓存、每集一次上限、保留暂停意图及后台不重启。普通测试默认跳过真实接口探针，构建成功不能代替联网验收。

最终检查：JUnit 共 170 项，161 项通过、9 项联网探针按默认配置跳过，0 失败、0 错误；Debug Lint 0 错误、209 条警告；Debug 构建成功。发布工具的 9 项 Python 测试和 `tools/release.py check` 通过，`git diff --check` 通过。Lint 警告明细保留在本机 `app/build/reports/lint-results-debug.*`。

当前有效实网探针为 `GuoAppLiveAcceptanceTest`，显式运行：

```sh
HONGGUO_GUOAPP_ACCEPTANCE=1 ./gradlew :app:testDebugUnitTest \
  --tests '*GuoAppLiveAcceptanceTest' --rerun-tasks --console=plain
```

该命令会联网并注册或复用独立测试身份。报告位于被 Git 忽略的 `app/build/reports/guoapp-live/`；其中 `device-private.json` 不属于交付材料。环境变量不属于 Gradle 的测试输入，重新启用探针需使用 `--rerun-tasks`。原设置 `configuredProfile` 的旧探针尚未转换为新身份管理，不能作为本方案验收入口。

## 已验证的真实接口

Kotlin 报告 `acceptance-1794493161317.json` 的 `ok=true`，测试实际执行而未跳过。结果如下：

| 项目 | 已验证结果 |
| --- | --- |
| 设备注册 | HTTP 200，返回有效身份并落盘 |
| 搜索 | 两页各 10 条，offset 0/10，有下一页 |
| 详情 | 73 集，剧集身份匹配 |
| 媒体 | 1080p、加密模型、16 字节派生 key、1 个备用地址 |
| CDN Range | HTTP 206、65,536 字节、MP4 `ftyp` |
| 目录 | 首、次页各 54 条 |
| 默认榜单 | 12 条 |
| 相关季 | 4 条，包含当前剧 |

上游 Go 独立对照还验证了同一 URL/body/身份下：无签名或 Argus/Ladon 占位值返回 HTTP 200 空正文，恢复完整签名后返回有效详情。这支持完整方案在此次环境可用，但没有分别消融每个签名字段。

## Redmi 真机与异常记录

本轮仅操作 Redmi Note 8 Pro（Android 16、arm64-v8a）。首次安装后注册、首页榜单、搜索 `3d`、100 集详情及 1080p 加密媒体实际出画面均通过。第一次在线首帧约 1.5 秒；第二、三集自动连播命中完整本地缓存，首帧约 0.35 秒。覆盖安装和冷启动后复用身份，观看历史恢复位置正常。

状态第一行已按要求显示 `当前第N集 · 清晰度 · 大小 · 缓存状态 · 当前秒数 / 总秒数`；截图实测示例为 `当前第5集 · 1080p · 7.1 MB · 已缓存 · 41s / 108s`。第二行继续展示下一集预取状态。

进度拖动已通过两条链路验证：第 21 集 Range 会话从 11,632ms 跳到 53,822ms，约 660ms 后恢复 READY 并继续出帧，之后结束并自动进入第 22 集；最终包第 11 集本地缓存从 426ms 跳到 56,529ms，约 209ms 后重新出帧，214ms 后恢复 READY/playing。拖动事件会立即刷新状态行。最终包还从第 24 集 43,837ms 续播到片尾并自动进入第 25 集。

22:54:29 的现场日志确认：第 11 集从本地缓存播放至 7,109ms 时，`c2.mtk.hevc.decoder` 在提交输入缓冲区时抛出 `MediaCodec.CodecException`，Media3 上报 `4003 / ERROR_CODE_DECODING_FAILED`。轨道为 HEVC `hvc1.1.6.L186`、1080×1920，能力标记为 `exceeds_capabilities`。随后重新选集可恢复首帧；这不能单独证明错误由码流等级、ROM 或某个驱动问题引起。

旧逻辑仅对损坏容器自动删除缓存并重试，所以这次硬解错误停留在手动重试界面。现已增加前台同一集一次自动重建，保留原播放位置、暂停意图及缓存；再次失败仍显示重试按钮。诊断新增平台 diagnostic/recoverable/transient 字段。自动恢复控制逻辑由回归测试验证；此偶发硬件错误尚未作为可控真机故障注入，不能宣称已消除根因。

本地现场截图、UI XML 和脱敏日志位于 `app/build/reports/guoapp-redmi/`，其中 `user-error-recovered.log` 保留上述事件。设备号、完整签名、动态媒体 URL、Cookie 和内容密钥不写入本记录。

开发验收时的 Debug APK 为 `app/build/outputs/apk/debug/app-debug.apk`，SHA-256：`fc6c2d6bad135b15fb5de27e5bddf89b040da9f69829c607cf137caae0b1b4cb`。通过 Redmi 已安装 `base.apk` 的 SHA-256 核对，两者一致。包名/版本为 `com.duanju.player`、`0.1.43 / 29`，APK 的 Debug 签名验证通过；它是开发验收包，正式 v0.1.44 另行打包。验收包冷启动的榜单、详情和播放模型均有有效 HTTP 200 正文，观察窗口未出现重新注册或新的 `player_error`。现场自然出现的硬解异常尚未在验收包中稳定复现。

## 系列多季与上线时间

详情页和播放页在详情加载成功后自动请求官方系列关系（`/reading/bookapi/plan/v/`），但只在“系列”页展示，选集列表上方不再重复显示横向卡片；自动请求保证“系列”页即时可用，也供跨季接续使用。系列页每季一行，显示季名、集数或“未上线”、上线时间，当前季带“当前”标记。

“系列”标签在关系成功加载后，以返回结果里是否存在其它季为准：有其它季才显示，否则连同下划线指示一起隐藏，停留在系列页时自动切回选集；首次加载完成前按标题中的“第 N 季”或接口 `season_index` 做临时提示。请求失败表示关系尚未确认，两页都保留可见的“系列”入口供重试，重试成功确认单季后再隐藏。

跨季接续沿用同一个播放器：

- 本季最后一集自然播完后，若“自动连播”开启且应用仍在前台，会保存本季进度，加载下一季详情，校验第 1 集存在且可播放，然后在同一播放页切到该季第 1 集。
- 关闭自动连播、退到后台、手动选集或离开页面都会取消在途换季；旧回调按剧 ID、播放代次和取消令牌丢弃。
- 返回前台仍保持暂停；用户明确点击播放后恢复季末接续许可，后台播放事件不能恢复该许可。
- 下一季尚未上线、第 1 集不可播放或详情加载失败时停在当前季并给出状态提示，不会跳集或错播。
- 下一季按接口 `season_index` 选择“比当前季大的最小一季”。系列接口经常不返回当前季，不能按列表位置硬接；没有季号时才退回接口同列表的相邻项。

系列页的“上线时间”取原项目同一字段：网页详情 `https://hongguoduanju.com/detail?series_id=<id>` 的 SSR 数据 `seriesDetail.first_visible_time`（Unix 时间戳，按中国时区转 `yyyy-MM-dd`）。系列接口本身不返回日期。系列加载后按季逐页补取，单个失败只是该季不显示日期；界面按 `MM-DD 上线` / `MM-DD 待上线` 展示，并在每次加载后即时回填。该字段来源确认于上游 `provider_detail_metadata.go` 的 `parseHongguoSortDetail` 与 `provider_sort_metadata.go` 的 `hongguoOnlineDate`。

## 播放恢复与预取策略（开发快照）

参考上游 `playback_session.dart`、`playback_recovery.dart`、`playback_preloader.dart` 和
`provider_hongguo_app.go`，本版补充以下机制（正常路径已真机验证，故障注入待补测）：

- 备用线路：播放模型已返回同清晰度的多个地址时，网络/容器类错误先轮换备用地址（直到该清晰度的备用地址用完），失败后再重新请求一次播放模型，仍失败才显示错误页；解码失败不换线路。
- 卡顿看门狗：前台、已出首帧且持续播放时，播放位置 20 秒没有前进即按“换线路 → 重新取流 → 错误页”恢复。
- 提前结束保护：播放器 `STATE_ENDED` 时若距真实片尾仍超过 2 秒，按失败恢复，不直接进入下一集。
- 预取时机：当前集起播 2 秒且已缓冲 5 秒以上才预取下一集，避免零时刻与首帧争抢带宽；不设片尾窗口，预取尽早完成以保障连播；失败后的冷却重试不受该门槛限制。
- 注册冷却：设备注册被服务端明确拒绝（4xx/业务错误/结构错误）后 10 分钟内不再重复注册；5xx 与网络错误不冷却，允许立即重试。

上述规则由 `PlaybackWatchdogTest`、`GuoAppDevicesTest` 和播放恢复回归覆盖；真机已验证预取时机、连播命中与系列日期，线路失效/断网等故障注入仍待补测。

## 仍有边界

- 上线时间按季请求网页详情；季数多时首次补齐需要数秒，失败季只隐藏日期，不代表接口判定未上线。
- `Playback.alternatives` 自 v0.1.46 起已由播放器消费做线路切换，规则见本文「播放恢复与预取策略」一节。
- Android 使用单份注册身份；没有迁入 Go 推荐续页的主/辅助双身份策略，也没有移植上游全部站源。
- 真实验收覆盖已列出的剧、页和媒体；未证明每个榜单、题材、剧集和网络环境均可用。
- 官方安全 SDK、Medusa v5 和其他客户端的深入逆向保留为独立研究，不构成本次已验证请求方案的前置。
- 上述结果来自开发阶段的 Debug 包。随后按用户要求提升为 v0.1.44 / 30 并直接构建正式签名包，不重跑测试、Lint 或真机验收；发布资产和范围见 [历史发布记录](releases-history.md)。
