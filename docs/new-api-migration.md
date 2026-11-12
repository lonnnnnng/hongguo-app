# 新版接口迁移与验收

> 本文记录 2026-11-09 的 v0.1.38 验收基线。当前源码版本、配方移除和 BVC2/POCO 验收以 [v0.1.39 发布记录](release-v0.1.39.md) 为准。

> 2026-11-12 工作区改用 guoapp 的完整 Argus/Ladon 与本机注册身份；当前方案见 [guoapp 迁移记录](guoapp-migration.md)。下文内置 profile、接口路径与历史设备结果按当时基线保留。

- 分支：`codex/new-api-playback`；文档仓库 `hongguo-docs` 基线 `a873f083`。
- 验收时间：2026-11-09（北京时间）；设备仅 `emulator-5554`，AVD `KClash_Release_API35`，Android 15/API 35。
- 包名 `com.duanju.player` 与签名身份保持不变；版本升级为 `0.1.38 / 24`，发布到私有 `hongguo-app` Release。

## 接口与播放方式

| 功能 | 新接口 | 行为 |
|---|---|---|
| 首页 | `reading/bookapi/bookmall/homepage/v/` | 只接受明确的 series_id；没有可播放卡片时请求新版 category 默认 short_play |
| 默认短剧 | `reading/distribution/category/landpage/v1/` | 首屏 18 条；不猜测 book_id 与 series_id 的关系 |
| 搜索 | `reading/bookapi/search/tab/v/` | tab_type=11，首屏搜索，直接使用封面及剧 ID |
| 热播榜 | `reading/bookapi/bookmall/cell/change/v/` | 独立页面；按返回 next_offset/session_id/rank_version 续页，filter_ids 累计已展示剧 ID |
| 详情/分集 | `novel/player/multi_video_detail/v1/` | 保留真实集号及禁播状态，按集号匹配 vid，禁止过滤后按下标错播 |
| 系列 | `reading/bookapi/plan/v/` | 详情页和播放页均直接展示接口关联；合并当前季，不再按标题猜分组或抓网页 |
| 播放 | `novel/player/video_model/v1/` | status=10，当前选择 1080p；CDN Range 在线解密 |
| 兼容播放 | `multi_video_model/v1/` → allowlisted fplay | 仅主模型空正文/结构不兼容触发；业务拒绝、缺少目标清晰度或不安全媒体地址不触发 |
| 预取 | 新详情/播放模型 + Range | 首帧后开始预取下一集，完整解密落盘后原子发布；切集优先读已有完整 MP4 |

Range 支持加密与明文 MP4，校验 206、Content-Range、总长及实际读取长度。在线会话的 URL/密钥不进入 Media3 URI 或诊断日志；切集和退出关闭旧会话。预取有整体 10 分钟截止时间、独立取消信号与受保护临时文件，取消或失败不得发布残片。当前集在线读取不自动成为整集缓存；下一集预取成品可继续沿用现有 LRU 与缓存管理。

榜单 offset 是服务端游标，不是展示条数：实测首屏 12 条、next_offset=10。分页使用服务端 offset，补充展示序号按已展示 ID 数接续，避免第二页重复 No.11/No.12。

## 身份配置与构建边界

**现在所有新版业务接口默认使用同一套内置 profile；普通 Debug 和 Release 构建均携带它，不再生成或回退随机请求身份。**

用户已确认将成功测试 profile 内置供其他机器使用。配置位于 `app/config/native-api-profile.json`，完整包含 32 个设备参数及 UA，来源为私有文档仓库 `client/profile.json`。构建校验字段和版本后复制到生成 assets；安装后自动加载，不需要导入或另传 Gradle 参数。`ts`、`_rticket` 和签名仍为每次请求实时生成，不重放历史请求头。CDN Range 使用播放模型返回的 URL/解密信息，不附加这套设备 query。

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

替换整套配置时可更新上述文件，或用 `-PhongguoApiProfile=/绝对路径/profile.json` 覆盖当前构建。缺失/损坏配置会使构建或启动明确失败，不会继续发送随机身份请求。配置按一个整体加载，调用层旧 deviceId/installId 参数不覆盖它。

配置含可复用的设备关联身份，仓库继续保持私有，APK 接收者也能提取该配置；目前没有执行发布。此前“仅 Debug 临时注入、不带参数的包没有 profile”的验收结论仅描述旧实现，已被当前内置方案替代。长期有效性、更多设备并发和不同网络仍需实测；不以单模拟器成功推断无限共享可用。

此前混合随机身份和设备参数时，搜索/播放曾返回 HTTP 200 空正文；完整 profile 成功不能证明每个字段都必需，也不能证明随机字段就是唯一根因。首页、榜单、详情曾在旧动态身份下成功，目前统一身份是已验收的实现选择。模拟器刚启动未联网时不计接口故障，均在网络 VALIDATED 后验收。

## 已验证

1. 首页经新版 homepage/category 返回真实短剧卡片。
2. UI 搜索 `3d` 返回真实列表；《归墟第一季》进入新版详情并显示 12 集。
3. 《归墟第一季》第 1 集：日志 source=range，出现首帧并持续播放；第 2 集 37.8 MB 在约 7.5 秒内完整预取。
4. 在线跳转到约 469 秒成功重新出帧；第 1 集结束后自动连播第 2 集，日志 source=local、39,674,419 字节，约 0.2 秒出首帧。随后开始预取第 3 集。
5. 《持械入宋：第一季》相关页展示第二季、第三季等接口关联；从第二季卡片进入详情和播放成功。第二季播放页“相关”也请求新 series 接口并展示第一季等关联，下一集 3.5 MB 预取完成。
6. 热播榜首屏、第二页均返回成功；最终 APK 第二页补充排名连续 No.13/14/15。从榜单《枝头春意闹》进入详情与第 1 集 Range 播放成功，下集 6.4 MB 在约 1.9 秒内预取完成，随后自动连播第 2 集，日志确认 source=local，并继续预取第 3 集。
7. 最终检查：114 项单测中 113 通过、1 项真实接口测试按默认规则跳过；Lint 0 错误、195 警告；Debug 构建成功。新增回归覆盖禁播/缺集、模型回退、系列关联、榜单游标/序号、Range 跨段/跳转/长度校验与取消，以及预取超时/原子发布。

本地证据目录：`app/build/reports/new-api-acceptance/`。含首页/搜索/详情/系列/榜单/播放截图、只保留路由类别与播放状态的日志，以及构建摘要。该目录为忽略的本地产物，不提交媒体、完整响应、身份或密钥。

## 默认内置 profile 复验（2026-11-09）

用户确认内置完整 profile 后，使用不带任何 profile 参数的普通构建重新验收。APK 中的
asset 与 `app/config/native-api-profile.json` 及原测试文件逐字节一致；Release 的
mergeReleaseAssets 输出也一致。本次仅构建/安装 Debug APK，没有构建或发布 Release APK。

- 环境：`emulator-5554` / `KClash_Release_API35`；启动后先确认 Wi-Fi VALIDATED。
- 启动日志 `profile=bundled`；首页与 category 成功，UI 搜索 `3d` 返回真实卡片。
- 《持械入宋：第一季》详情显示 100 集；系列返回后从第三季卡片跳转详情，进入第 1 集。
- 第 1 集 `source=range`，12:16:31 出首帧；下一集 3,722,540 字节完整预取后，第 1 集于
  12:17:28 结束，第 2 集自动切换 `source=local` 并出帧，随后第 3、4 集也连续命中缓存。
- 播放器“相关”页新 series 接口成功，显示第三季与第一季等关联。
- 热播榜首屏与第二页均成功，第二页展示 No.13 起连续编号；从第二页《退役归来，这个保镖不好惹》
  进入详情和第 1 集 Range 播放，首帧后进度持续前进；下一集 4.4 MB 约 4.7 秒完成预取。
- 单测：117 项，116 通过、1 项真实上游测试默认跳过；Lint：0 错误、195 警告；Debug 构建通过。
  新增回归确认不同调用方 ID 也使用整套内置身份、缺配置不发请求、无效配置错误不暴露字段值。
- APK：`app/build/outputs/apk/debug/app-debug.apk`，29,996,070 字节；SHA-256：
  `02e5506783573abaacc7beddfad914b31e66d5b1899e7fc9f5653e5df632b4fa`。
- 本轮证据：`app/build/reports/bundled-profile-acceptance/`，含截图/XML、脱敏路由/播放日志与 checks.json。
  验收结束已退出播放页。未操作两台连接的真机，未提交、推送或发布。

## 保留边界

- 目前只实现已明确验证的热播榜。推荐榜、预约榜及系列剧/漫剧/真人剧/AI 剧/演员等多维榜单，按本轮约定等待接口补充。
- 首页分类/分页尚未恢复；搜索目前只请求首屏。系列接口空关联时只显示当前剧。
- 真实播放验收走主 video_model；兼容 fplay 分支和明文 Range 由合成测试验证，本轮未取得真实上游覆盖。
- v0.1.38 已移除 App 在线版本检测。2026-11-09 工作区进一步删除旧接口配方：设置入口、启动后台刷新、内置配方、下载/验签/覆盖存储和旧请求栈均移除；新版签名、路径和媒体协议随 APK 维护，内置完整 profile 保留。
- 签名、CENC 与 DataSource 的来源和许可见 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。
