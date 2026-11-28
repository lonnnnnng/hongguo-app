# 接口与签名（当前实现）

更新：2026-11-28。当前版本 `0.1.61` / versionCode `47`。历史取证与旧配方接口已移除，如需追溯请查看 git 历史。

应用直连上游新版接口，不经过自建服务。所有请求由 `app/src/main/java/com/duanju/player/core/nativeapi/NewApiClient.kt` 统一发出，签名与身份分别由 `GuoAppSigner.kt`、`GuoAppDevices.kt` 提供。

## 参考实现

当前接口路径、请求参数、签名算法、设备注册流程与播放模型解析，主要参考开源项目 [Xanerix/guoapp](https://github.com/Xanerix/guoapp)，基线提交 `62fb9d4e778e2f44c6ac64da7368921630b2dc5f`：

| 本项目文件 | 上游对应文件 | 内容 |
| --- | --- | --- |
| `GuoAppSigner.kt` | `provider_hongguo_player_sign.go`、`provider_hongguo_comment_sign.go` | Gorgon/Argus/Ladon 签名、SM3 与填充 |
| `GuoAppProfile.kt` | `provider_hongguo_app.go` | UA、aid、版本号、设备 query 与注册 body |
| `GuoAppDevices.kt` | `provider_hongguo_device.go` | 设备注册、身份复用与冷却 |
| `GuoAppPlayback.kt` | `provider_hongguo_native_media.go` | 播放模型、清晰度、密钥与备用地址 |
| `NewApiClient.kt` | `provider_hongguo_detail.go`、`provider_hongguo_search.go`、`provider_hongguo_catalog.go` | 详情、搜索、榜单请求流程 |

系列关系与上线时间另参考同一仓库提交 `0f587ed7ca57f0f8c5d7f75485cac5842c180aa5` 及公开站源 `provider_detail_metadata.go`、`provider_sort_metadata.go`。

2026-11-23 对照 `Xanerix/guoapp` 当前提交 `6d4516e691d64f91992f6dc04fdd498b383e46ef`
及其独立红果模块 `guoapp-modules/hongguo` 提交 `cdf8a24b83df522aeceff860b45f1cb2efa2f286`（1.0.7），
并参考尚未合并的 [PR #5](https://github.com/guoapp-modules/hongguo/pull/5) 请求参数与签名头线索。
Web 项目已通过同身份、同分集的对照验证：补齐版本字段并省略批量入口的 `X-Helios` 后恢复取流。
本项目将相同调整用于手机、电视共用的 Kotlin 请求层，继续保留安卓的 `device_level=3` 与 ByteVC2 支持。

上游以 GPLv3 发布，本项目改编文件使用 GPL-3.0-only，许可与完整来源见 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。上游变更不代表本项目已验证，调整接口或签名前应先对照该仓库当前实现与本文记录，再补真机验收。

## 端点一览

| 用途 | 方法 | 地址 | 代码入口 |
| --- | --- | --- | --- |
| 设备注册 | POST | `https://log.snssdk.com/service/2/device_register/` | `registerDevice()` |
| 榜单 | GET | `https://api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/bookmall/cell/change/v/` | `rankingPage()` |
| 搜索 | GET | `https://api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/search/tab/v/` | `searchPage()` |
| 搜索联想 | GET | `https://hongguoduanju.com/incent_resource/suggestion?app_id=8662&query=<词>&count=10` | `suggestions()` |
| 剧集详情 | POST | `https://api5-normal-sinfonlineb.fqnovel.com/novel/player/video_detail/v1/` | `detail()` |
| 系列关系 | GET | `https://api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/plan/v/` | `seasons()` |
| 播放模型（V5） | POST | `https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1/` | `playback()` / `PlaybackV5` |
| 播放模型（V5 空响应回退） | POST | `https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/v1/` | `playbackModelAt()` / `PlaybackV5` |
| 兼容播放模型（回退） | POST | `https://api5-normal-sinfonlineb.fqnovel.com/novel/player/multi_video_model/v1/` | `referencePlayback()` |
| 兼容媒体资源 | GET | `fallback_api` 返回的 `https://vas-lf-x.snssdk.com/video/fplay/...` | `referencePlayback()` |
| 首页分类流 | POST | `https://api5-normal-sinfonlineb.fqnovel.com/reading/distribution/category/landpage/v/` | `home()`（历史页 `LibraryFragment` 使用） |
| 网页上线时间 | GET | `https://hongguoduanju.com/detail?series_id=<id>` | `HongguoWeb.releaseDate()` |

榜单、搜索、系列为 GET + query；详情、播放模型、注册为 POST + JSON body。搜索联想是唯一不签名、不需要设备身份的接口，独立域名、独立超时（连接/读取 5 秒、整体 8 秒、响应上限 256 KiB），失败只隐藏联想面板，不影响正式搜索。手机端与电视端共用该接口和解析：手机在搜索页以覆盖列表展示，电视端在输入框下方以横向词条条展示，方向键选择、确认键填入并发起搜索。兼容播放模型返回的 `fallback_api` 必须通过 `https://vas-lf-x.snssdk.com/video/fplay/` 且无 userinfo，否则按结构错误拒绝。

## 搜索联想

`NewApiClient.suggestions()` 请求 `https://hongguoduanju.com/incent_resource/suggestion`，参数 `app_id=8662`、`query`、`count=10`；带 `www` 会 301，直接用裸域。响应为 `suggest_list`（也可能在 `data.suggest_list`），`SearchSuggestions.parse()` 只保留 `short_play_name`、`short_play_category`、`common_query`、`actor_name`、`short_play_actor` 五类词条，按名称去重、合并连续空白、最多 10 条；`title`、`video_topic`、`short_play_role` 在 `tab_type=29` 下通常无结果，直接丢弃。

UI 侧输入防抖 250ms，只对正在编辑的关键词请求；提交搜索、清空输入或面板失焦时取消在途请求。词条标签：短剧 / 热搜 / 题材 / 演员。

## 请求签名

`GuoAppSigner.request()` 的规则：

- 最终 query 由 `GuoAppProfile.device`、`device_id`、`iid` 与业务参数合并后按键排序编码，空格为 `+`，`~` 保留；签名与发送使用同一份编码结果，签名后不再重编码。
- 每次请求追加 `_rticket=<毫秒时间戳>`，签名头包含 `X-Khronos`、`X-Gorgon`、`X-Argus`、`X-Ladon`、`X-SS-Req-Ticket`，POST 另加 `X-SS-STUB`（body 的 MD5）。
- 固定 UA 与 aid `8662`、版本 `7.3.5.32` 在 `GuoAppProfile` 中维护，改动需整体验证。
- 时间戳取 `now/1000` 的 32 位无符号值；nonce 为 11 字节随机数。

## 设备身份

- 与 guoapp 一致的主/辅双身份：首次需要身份时调用注册接口，返回 `device_id` / `install_id`；两者必须是 1～32 位数字且不能全为 0。
- 身份以 `schema=2` 的 JSON 保存在 `SharedPreferences("guoapp-device-v2")` 键 `identity`（`primary`/`helper` 两槽）；旧 `schema=1` 单身份格式升级迁移为主身份；保存成功后才发布给并发请求。
- 通用请求只用主身份；取流失败时依次换辅助身份、轮换新注册的辅助设备重试（与 guoapp `appMedia` 一致的三 lane）。
- 播放主入口空正文（`Kind.EMPTY`）时，先使用相同身份、请求体及 V5 签名访问批量入口；两者均为空才触发设备轮换，每条 lane 最多 3 次。通用请求沿用原有空响应轮换；业务拒绝不换号。
- 服务端明确拒绝（4xx、业务错误、结构错误）后冷却 10 分钟；5xx 与网络错误不冷却。
- APK 不打包共享 profile；`assets/native-api-profile.json` 会被发布校验拒绝。

## V5 播放链路（0.1.54 起）

- 首选端点：`GET https://api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1/`，查询使用 7.3.5.32 / `73532` 目录身份与独立分集 ID。
- 上游 `video_tab` 空正文或未返回分集模型时，回退到 `POST https://api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1/`；其空正文时再用同域 `/novel/player/multi_video_model/v1/`。两个 player 入口使用 7.4.3.32 / `74332` 查询和同一 V5 算法。
- 播放 query 使用独立版本 `74332` / `7.4.3.32`、`channel=vivo_8662_64`、`device_type=PGT-AN10`、`os_version=12`，并带 `_rticket`；不再使用 Gorgon/Argus/Ladon。
- `video_tab` 使用 `GuoAppProfile` 的完整 7.3.5.32 目录参数，GET 无 body，以 V5 生成 `X-Khronos`、`X-Helios`、`X-Medusa`，不带 body 摘要。
- 两条 player 入口的 `version_code`、`manifest_version_code`、`update_version_code` 均为 `74332`，与 `version_name=7.4.3.32` 一致，在签名前补齐。主入口保留完整 V5 头；批量备用入口省略 `X-Helios`。
- 签名由 `PlaybackV5` 按上游 V5 实现生成（hash/carrier/helios/medusa 与上游逐字节一致，见 `PlaybackV5Test`）。
- body：`{"biz_param":{"detail_page_version":0,"device_level":3,"disable_digg_stat":false,"disable_video_relate_book":false,"need_all_video_definition":true,"need_mp4_align":false,"use_os_player":false,"use_server_dns":false,"video_platform":1024},"mixed_video_id_map":{"1004":["<vid>"]},"dr_scene":"player"}`。
- 响应：`data["1004"]["<vid>"].video_model`（对象/JSON 字符串/Base64），再交给既有 `GuoAppPlayback.parse`。
- 每个入口先等待全局请求间隔，再重新签名；同一身份下两个请求使用完全相同的分集 ID、清晰度参数和 body 字节。
- 旧 `/novel/player/video_model/v1/` 不再作为主链路。两条 V5 入口与身份轮换都失败后，保留既有 `EMPTY/STRUCTURE` 旧兼容链；403/429、业务拒绝及网络错误不会触发入口回退。
- 两个入口共用 `parsePlayerModel()`，严格按分集 ID 取模型。继续保留 480p/720p/1080p 选择、同档备用地址以及 ByteVC2 原生软解资源，不套用服务器端过滤 ByteVC2 的规则。

### 2026-11-20 空响应定位

Kotlin 真实请求复现：同一新注册身份、`device_level=3`、V5 签名下，主入口返回 HTTP 200、
0 字节；仅更换为同域批量入口后返回约 24 KiB JSON、1080p 媒体和可解析的 16 字节内容密钥。
这与 Web 项目本次故障相同：原入口空响应，旧签名回退不能恢复。空响应没有上游原因码，
不能把它直接解释为设备失效。安卓实现已经在排队后签名，也没有 Web 设备池的 A → B → A 循环。

### 2026-11-24 取流入口迁移

11 月 24 日线上 Web 日志和安卓联网验收再次显示，两条 player 入口在所有已注册身份上均返回 HTTP 200、0 字节；
安卓辅助设备轮换后仍相同。对照 `guoapp-modules/hongguo` v1.0.6 的取流实现，发现其已在 11 月 20 日把 `video_tab`
设为首选入口，使用 api5 B 域与 7.3.5.32 目录查询参数。使用同一实际注册身份、同一分集和 V5 签名请求该入口，
api5 B 返回约 23 KiB JSON，按 `data.video_model_data[vid]` 能解析到 1080p 模型；api5 A 上此路径仍为空。

当前安卓代码已将 `video_tab` 作为首选并保留两条 player V5 入口兼容回退。Web 代码也采用相同顺序；
空正文后才轮换辅助设备，清晰度、加密密钥解析和 ByteVC2 支持不变。

播放模型返回媒体 URL 后，CDN 还可能把 HTTP Range 请求重定向到另一条签名 HTTPS 地址。安卓原生取流现在最多跟随 5 次 HTTPS 跳转，
协议白名单拒绝从 HTTPS 降级到 HTTP；仅本机测试地址可使用 HTTP，且原生媒体链不跟随其重定向。
模型接口成功与媒体 Range/CENC 成功分别验收，不能只凭 API 返回 200 判定播放恢复。

### 2026-11-28 Medusa 签名兼容修复

v0.1.60 实际联网请求显示：详情正常，`video_tab` 和两条 player V5 入口均为 HTTP 200 空正文，
多个新注册设备重复相同结果，最终设备注册被 HTTP 444 拒绝。Web 使用同一设备、同一分集对照，
仅切换请求版本 `73532` / `74332` / `74532` 或移除 Helios 均不能恢复。

当前独立模块仓库无法公开访问，因此读取 [guoapp app-v2.0.4-116 官方发布包](https://github.com/Xanerix/guoapp/releases/tag/app-v2.0.4-116)
内置红果 JS（SHA-256 `bbb1d37012c51bad6a2785752969ae0640072ca0ce84b65d9abd0175b5bdae6e`）核对实现：
进程标识增加 `A` 前缀，顶层字段 16 携带同一标识，字段 21 为 `312`。只同步这三处，Web 原设备即返回约 23 KiB 的 1080p 模型。
安卓同步同样的签名内容，请求版本、媒体解析、清晰度和原生解码链保持原有逻辑。

`app/src/test/resources/v5/signing-v5-upstream.json` 来自上述上游 JS 独立运行，固定时间、合成身份与从 0 递增的随机字节流，
先签 POST，再在同一进程签 GET；Go 与 Kotlin 均逐字节核对 URL 和所有签名头，避免只用自身实现验证自身。

### 2026-11-23 请求兼容修复

Web 同身份、同分集的对照请求表明，原 player 主入口和批量备用入口均可能返回 HTTP 200、0 字节；
仅补齐 `manifest_version_code=74332` 仍未恢复，批量入口同时省略 `X-Helios` 后才取得播放模型。
安卓此前使用相同的版本字段与签名头组合，本次同步这两处调整，真实 Kotlin 取流与解密验证已通过。
主入口继续携带完整 V5 头，批量入口保留新鲜生成的 Medusa、时间戳及精确 body 摘要；签名算法不变。

## 播放模型解析

`GuoAppPlayback.parse()` 的候选规则：

1. `data.video_model` 可能是对象、JSON 字符串或 Base64 字符串；`status` 存在且不等于 `10` 视为不可用。
2. `video_list` 支持数组或对象；清晰度取 `definition` 中的数字，缺失时用宽高较小值。
3. 地址依次读取 `main_url`、`backup_url`、`backup_url_1`、`backup_url_2`、`backup_urls`、`url_list`，只接受 HTTPS 且无 userinfo 的地址。
4. 加密候选必须带 `spade_a`，且 `encryption_method` 为空或 `cenc-aes-ctr`；否则丢弃。
5. 选择不高于请求清晰度的最高档；同档优先 `h264/avc1`，其次 `hevc/h265/bytevc1`，最后 `bytevc2/bvc2`。
6. 主地址之外的地址作为 `alternatives`，供播放失败时切换线路。

`playback()` 首先处理 V5 主入口的 `EMPTY`：切换同身份的 V5 批量入口。
之后才按既有 `EMPTY/STRUCTURE` 规则尝试辅助身份与旧兼容播放模型；兼容地址解析后再请求资源，校验 `key_seed` 解密结果必须是安全 HTTPS。

## 错误与限制

- `ApiException.Kind` 区分 `EMPTY`、`HTTP`、`BUSINESS`、`STRUCTURE`、`MEDIA`、`NETWORK`、`OTHER`，界面按类型决定重试还是提示。
- 业务码检查覆盖 `code`、`Code`、`BaseResp.StatusCode`、`base_resp.status_code`，任一非 0 即失败。
- 单次请求连接超时 10 秒、读取超时 20 秒、总期限 35 秒；响应上限 16MB；不跟随重定向。
- 全局请求间隔约 300ms（`awaitRequestSlot`），避免并发触发上游限流。
- 诊断日志只记录路由、阶段、异常类型与耗时，不拼接含签名参数的 URL。
- V5 主入口标记为 `playback_v5`，V5 批量入口标记为 `multi_model_v5`，旧签名批量入口仍为 `multi_model`；回退事件记录 `reason=empty`，不记录设备身份或密钥。

## 播放恢复验证

普通单测 `PlaybackEndpointRecoveryTest` 覆盖同身份入口回退、精确分集与 body、V5 签名、画质和
密钥绑定、完整版本字段、批量入口省略 Helios、ByteVC2 保留、取消、HTTP/业务/网络错误以及先尝试两入口后轮换身份。
`NativeApiClientTest` 继续覆盖两条 V5 入口耗尽后的旧签名兼容链。

显式联网验收（临时注册身份只存在进程内，不读取手机或 Web 服务的设备池）：

```sh
HONGGUO_PLAYBACK_RECOVERY_ACCEPTANCE=1 ./gradlew :app:testDebugUnitTest --tests '*PlaybackRecoveryLiveAcceptanceTest' --rerun-tasks
```

可选设置 `HONGGUO_PLAYBACK_RECOVERY_FFMPEG=/path/to/ffmpeg`，额外完整下载三部剧首集，
使用 Kotlin `NativeRemoteVideo` 解密后验证文件开头和中段的音视频解码。报告在
`app/build/reports/playback-recovery/acceptance.json`，只包含分集号、清晰度、字节数及验证结果；临时视频自动删除。

2026-11-23 实测结果：

- 剧集 `7709114780467858456` 第 1/106/210 集、《公路求生榜一说她要走到公路尽头第三季》第 1/104/207 集、《0174号奖券》第 1/45/88 集，均取得 1080p，并通过开头和中段的 Range/CENC 解密读取。
- 三部首集完整下载，FFmpeg 开头和中段各解码 3 秒，音视频双轨正常；指定 720p 时三部均返回 720p。
- 全程只使用首次注册的身份，没有因主入口空响应反复注册设备。

本次没有连接手机或投影仪，尚未执行真机播放验收；JVM 联网与解码验证不能覆盖设备硬解、画面渲染和遥控器操作。

## 维护约定

接口路径、签名参数与 UA 随 APK 发布，不通过在线配置更新。改动接口层后必须同步更新本文与 `docs/architecture.md`，并重跑单测与真机播放验收。
