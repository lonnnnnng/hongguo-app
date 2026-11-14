# 搜索分页与结果信息

作者：long。更新：2026-11-10（北京时间）。功能纳入 v0.1.42 / 28；发布验证见 [历史发布记录](releases-history.md)。下文保留实现阶段的验收记录。

## 接口与游标

`NewApiClient.searchPage` 继续使用内置 profile、动态签名和现有 API5 主机，GET `/reading/bookapi/search/tab/v/`。首屏保持 `tab_type=11`、`tab_name=store`、`count=20`、`offset=0`。续页从综合 tab 响应读取 `next_offset`、`search_id`、`passback`，三项一起随下一次请求重新签名。

`SearchCursor` 绑定关键词，不跨搜索复用，也不持久化。首屏的 cell 可以展开为多季，返回 8 张剧卡时 next_offset 仍可能是 6，因此不能用显示数量、count 或累计列表长度推算 offset。服务端 has_more 为真但游标缺失、越界或不前进时，保留结果并提示重新搜索。

## 页面行为

- 上滑到列表末尾附近自动加载下一页，也可点击底部“加载更多”。续页按系列 ID 去重并原地追加，保持阅读位置。
- 网络失败保留列表和失败游标，底部点击重试相同页面；业务拒绝或结构变化提供重新搜索入口。
- 过滤后空页或全重复页若游标仍推进，保留手动“继续加载”，暂停自动连取；不能把这一页当作末页，也不能无休止自动请求。
- 修改关键词立即取消原请求、清除列表和游标；迟到响应须匹配当前关键词与请求对象，不能污染新搜索。
- 页面销毁取消请求；与原搜索行为一致，Activity 重建后恢复关键词并重新请求首屏。普通进入详情再返回搜索保留原 Activity 的列表与滚动状态。

## 卡片内容与过滤

搜索使用独立的 `SearchResponse` / `SearchEntry`，不改变榜单、详情或播放解析。只沿 `data`、`cell_data`、`lynx_data` 内容容器读取 `video_data`；预约 `subscribe_items` 容器不进入可播放列表。

整剧结果需要正数系列 ID、有效集数，且 episode 字段不能明确为 false。缺集数的单集视频、零 ID、预约预告不会误进整剧详情。content_type 不作为唯一判据，因为不同接口代际的枚举有变化。保留明确禁播的整剧卡片并标注“暂不可播放”，不允许点击进入播放流程。

| 展示 | 出参及处理 |
| --- | --- |
| 标题、评分 | title / video_detail.series_title；score 有效时显示 |
| 类型 | category_schema JSON 数组的 name，去重后最多三个；不执行其中 schema 链接 |
| 推荐标记 | tag_info.text，缺失时尝试 recommend_reason_list 内对应字段 |
| 热度 | rec_text 保留服务端文案；缺失时用 play_cnt 显示播放计数，不混淆两者 |
| 集数状态 | video_detail.episode_right_text；缺失时按 series_status 展示共 N 集、已更新 N 集，状态未知只写 N 集 |
| 推荐说明 | rec_tags 选一条榜单文案，没有则选收藏文案，避免堆叠所有标签 |
| 简介 | video_detail.series_intro 优先，回退 video_desc，最多两行 |

标题沿用14sp；复用现有主题颜色、封面和卡片样式。更新信息允许两行以适配窄屏大字体，字段缺失时隐藏对应行。角色名 role 不当作演员展示。所有展示字段来自搜索响应，不额外请求逐条详情。

## 验证与边界

通过实际 `NewApiClient.searchPage` 和内置 profile 复验“持械入宋”三页：offset 为 0、6、26，分别返回 8、19、20 部整剧；评分、分类、热度、集数状态、简介均成功解析。末页与上游游标自然过期未实测，不承诺上游长期返回同样数量或顺序。

`SearchResponseTest` / `NativeApiClientTest` 覆盖内容类型过滤、Lynx 多季展开、缺字段、游标编码和隔离；`SearchPaginationRegressionTest` / `AsyncPageRegressionTest` 覆盖滚动分页、失败重试、去重、迟到响应、页面重建及卡片复用。Robolectric 原生绘制检查普通/大字体、明暗色和窄屏布局，图片为占位封面；不是设备端视觉验收。

真实接口测试只在设置 `HONGGUO_SEARCH_ACCEPTANCE=1` 后运行，普通 CI 跳过。计数报告在 `app/build/reports/search-live/final-acceptance.json`，布局渲染在 `app/build/reports/search-ui/`，均为忽略的本地产物。

最终检查：119项测试，116通过、3项真实接口测试默认跳过，失败0；搜索真实接口测试已另外显式运行并通过。Lint 0错误、204警告，Debug构建成功。未安装设备、未提交、未推送、未发布。

```sh
HONGGUO_SEARCH_ACCEPTANCE=1 ./gradlew :app:testDebugUnitTest --tests 'com.duanju.player.core.nativeapi.SearchLiveAcceptanceTest'
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```
