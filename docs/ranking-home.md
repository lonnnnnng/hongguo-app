# 完整排行榜首页

作者：long。更新：2026-11-10（北京时间）。功能纳入 v0.1.42 / 28；发布验证见 [历史发布记录](releases-history.md)。下文设备验证为实现阶段的记录。

## 来源与入口

文档仓库位于当前项目 `hongguo-docs/`，已从 `a873f08` 快进到 `f0976cd`。新增接口说明主要来自 `909ef32`；后续两次提交为原生 UI 抓包工具及参数修复。主要参考 `docs/interfaces/ranking-catalog.zh-CN.md` 和 `today-captured-interfaces.zh-CN.md`。

原始响应进一步核实：顶层分类为全部、系列剧、漫剧、真人剧、AI剧、角色、演员。“character” 展示名为角色；演员是 `ranklist_celebrity`。文档表格中的部分名称和组合数量有偏差，App 以实际 `cell_selector.outer_row.items` 及嵌套 `sub_cell_selector.outer_row.items` 为准，不硬编码整套目录。

| 分类 | selected_items | 当前子榜 |
| --- | --- | --- |
| 全部 | all | 推荐榜、热播榜、臻果榜、预约榜、新剧榜、热搜榜、追更榜、必看榜、收藏榜 |
| 系列剧 | series_album | 推荐榜、新季榜 |
| 漫剧 | comic_series_rank | 推荐榜、热播榜、新剧榜、预约榜、热搜榜 |
| 真人剧 | human | 推荐榜、热播榜、新剧榜、预约榜、热搜榜、必看榜、收藏榜 |
| AI剧 | ai_playlet | 推荐榜、热播榜、新剧榜、预约榜、热搜榜、必看榜、收藏榜 |
| 角色 | character | 无子榜，空 sub_selected_items |
| 演员 | ranklist_celebrity | 剧星榜、星光榜 |

共 7 类、33 个入口，其中 30 个剧榜、1 个角色榜、2 个演员榜。原始捕获中演员两榜只有配置声明，本次通过 App 签名和内置 profile 实际请求补齐验证。

## 请求与解析

`NewApiClient.rankingPage` 沿用当前已验收的 `api5-normal-sinfonlinea.fqnovel.com` 和 `/reading/bookapi/bookmall/cell/change/v/`，不照抄抓包中不同环境的 host 或字面 `v:version` 路径。业务参数使用 `cell_id=7470092475068071998`、`tab_type=26`、`limit=0`、`client_req_type=2`、`client_template=2`，分类和榜型由选择值带入。

分页使用响应 next_offset、session_id、rank_version 和累计 filter_ids；游标属于具体分类+榜型，不允许跨榜复用。rank_version 允许空字符串：本次推荐榜续页即有该情况。filter_ids 累计原始条目 ID；列表去重及补充名次使用独立已展示实体集合，避免服务端 offset=10 但首屏返回12条造成名次重复。

- 普通剧集：读取 `video_data`、series_id、集数、榜单指标和副标题，正常进入原详情/播放流程。
- 系列剧：`jump_schema` 中明确的 `video_series_id` 是点击目标，不能拿卡片代表最新季的 series_id 代替。仅接受已知 `dragon8662://videoDetail` 路由并提取数字 ID，不直接执行服务端任意 URL。
- 预约剧：显示期待值、预约人数、预计上线信息；未上线时展示信息和相关搜索，不调用不存在的分集播放。
- 人物：解析 `ugc_user_data.user_info.base_info` 的名称/头像与星光指标。人物 ID 保持字符串，不能作为短剧 ID。点击展示已有资料并可搜索相关短剧；人物主页、关注、预约操作未接入，不假设存在对应可用路由。

## 页面与状态

MainActivity 首次打开排行榜，底部保留排行榜/历史/设置三个入口。原 Library 推荐页退出主导航，旧组件保留供历史离线回归。顶部搜索进入原 SearchActivity；分类与榜型两行横向切换。分类采用文字标签和选中下划线，榜型仅选中项显示30dp浅色底，两行统一13sp并缩小横向留白，移除两行之间的额外间距，点击区域保持48dp。榜单剧名采用与历史页一致的14sp medium。榜单采用带名次、封面、指标和说明的列表。

每个榜保存独立列表、游标和滚动位置；hide/show、前后台及换肤 Activity 重建保留内存状态，不在恢复页面时重复请求。首次请求尚未返回时切走，原请求继续完成并写入对应榜缓存；切回不再重复请求。显式下拉刷新才取消该榜旧请求并从首屏重载。进程被系统回收时只保存选择项，重新加载当前榜，不将响应 session 写入持久存储。刷新失败保留内容和旧游标；重试刷新仍从首屏开始。迟到结果只更新自己的榜，不覆盖当前选择。目录删除当前榜时切换到仍存在的分类/子榜。

## 题材筛选

榜型栏右侧新增固定分类入口，目录及中文名称由每个榜型的 `panel_selector` 下发；使用 `panel_selected_items` 请求题材。列表、分页及滚动状态按分类、榜型、题材隔离。已加载条件切回不重复请求。完整中文选项、实现及验收说明见 [排行榜题材筛选](ranking-filters.md)。

## 详情与播放页按钮统一

2026-11-10进一步完善榜单与详情的展示字段：封面名次角标、题材人物、简介、收藏/点赞标签，以及详情热度/集数状态/题材信息。字段来源和验证边界见 [榜单与详情信息](ranking-detail-metadata.md)。

详情页主播放、播放失败重试使用短圆角浅底色，保持48dp点击区、34dp可见背景；选集/相关页签统一13sp。两页分组使用30dp轻底色选中态，减少横向留白和组间距；剧集按钮的点击高度保持48dp、可见格子36dp，当前集及禁播状态由共用背景 selector 表达。播放器中央侧按钮为48dp、播放/暂停为52dp，底部单行进度与工具区结构保持原样；快进/快退数字在视频遮罩上使用固定白色。行为继续由原有选集、重试、全屏与控制器逻辑处理。

## 验证

- 实际上游请求：33 个入口首屏及第二页均成功，首屏合计352条、第二页345条；演员两榜和角色榜每页15条。报告：`app/build/reports/ranking-live/report.json`（忽略目录，不提交动态身份/响应）。
- 系列榜：推荐榜、新季榜首条 jump_schema 目标分别返回100集、81集可播放详情。报告：`app/build/reports/ranking-live/series-targets.json`。
- 回归覆盖：目录解析、空版本游标、重复条目、系列目标、人物/预约不误播、切榜隔离、失败重试、页面重建、目录移除、顶部搜索和窄屏大字体布局。
- 真实接口测试通过环境变量 `HONGGUO_RANKING_ACCEPTANCE=1` 显式启用；默认工程测试跳过，避免普通 CI 访问上游。
- 模拟器：`Hongguo_Release_API35` 已安装并启动，新版榜单请求日志成功。CUA 无法识别模拟器窗口；未使用 ADB 点击/截图，未宣称像素外观或用户完整流程验收。布局通过 Robolectric 320dp/大字体/深色与普通尺寸检查。
