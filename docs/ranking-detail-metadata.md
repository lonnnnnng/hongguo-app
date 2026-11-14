# 榜单卡片与详情信息

作者：long。更新：2026-11-10（北京时间）。功能纳入 v0.1.42 / 28；发布验证见 [历史发布记录](releases-history.md)。下文保留使用 0.1.41 / 27 测试包时的验收记录。

## 榜单卡片

按用户提供的参考图，名次移动到封面左上角，前三名分别使用橙、绿、蓝角标；标题保留与历史页面一致的14sp，榜单指标在标题右侧，窄屏或大字体移到下一行。

从原有 cell/change 响应直接读取，不逐条请求详情：

| 信息 | 来源 |
| --- | --- |
| 热度或榜单指标 | rec_text_item.RecommendText，保持期待值、星光等指标原义；仅热度显示火焰图标 |
| 剧种、题材、人物文案 | 优先 sub_title_list[].content，缺失时回退 sub_title、category_schema |
| 剧情简介 | video_desc，回退 video_detail.series_intro |
| 收藏、点赞、评分等标签 | secondary_info_list[].content，保持服务端文案 |
| 新剧等状态 | tag_info.text |

部分返回只有 recommend_reason_list JSON 字符串，解析其中同名展示字段作为回退。统计采用金色轻标签，状态采用绿色轻标签，支持自动换行；缺失数据不生成空标签。标签只是信息，不触发收藏或点赞请求。

预约内容保留上线说明和预约信息，人物仍打开资料弹框，系列继续使用 jump_schema 指定的详情目标；指标不互换。弹框保留新增的统计标签文本。榜单分类缓存与分页行为保持现有实现。

## 详情信息

multi_video_detail 响应中原有分集解析保持不变，扩充 SeriesDetail 的可选展示字段：

- 集数状态优先 episode_right_text，缺失时结合 episode_cnt 和 series_status；未知状态不推断为连载。
- 热度优先 series_sub_title_list 内热度文案，再读取 hot_score；热度与 series_play_cnt 分开。
- 题材从 category_schema 的 name 提取；secondary_infos 中明确的季数文案也作为标签。只读取文本，不执行 schema。
- 收藏/点赞优先剧级 rec_tags / secondary_infos 文案，缺失时使用 followed_cnt / digg_cnt 的正值；不累加分集点赞，不把0展示成“无点赞”。
- 评分只在明确 score 或评分文案存在时展示；video_tag_info 提供爆剧等标签。
- role 若存在，标为角色；没有字段时隐藏，不假定是演员。

布局将热度和评分突出在海报右侧，集数/播放量/完结状态位于其下，收藏/点赞使用同一套统计标签。题材横排放在海报下方并可换行，简介沿用已有展开/收起行为。

## 验证

真实接口复验热播、推荐、预约、角色和系列5个榜单成功。热播首屏12项全部有副标题和简介，10项有统计标签；当前两条详情样本具有热度、收藏和题材，但没有评分、角色及有效点赞数据，因此详情隐藏这些缺失字段。榜单与详情各自使用当前接口数据，不跨剧拼接或挪用旧卡片统计。

计数报告位于忽略目录 app/build/reports/metadata-live/report.json。手动启用：

```sh
HONGGUO_METADATA_ACCEPTANCE=1 ./gradlew :app:testDebugUnitTest --tests 'com.duanju.player.core.nativeapi.MetadataLiveAcceptanceTest'
```

解析测试覆盖标签、类型、简介、缺失字段和统计口径；布局测试用Robolectric原生绘制，在430dp普通字体和320dp/1.3倍字体、明暗主题分别验证并保存榜单/详情渲染图。渲染图使用占位封面，不能代替手机上的实际体验。输出位于 app/build/reports/metadata-ui/。

最终检查：127项测试，123通过、4项真实接口测试默认跳过，失败0；本次新增真实接口验收已另行显式运行。Lint 0错误、205警告，Debug构建成功。18:28（北京时间）已覆盖安装到POCO F2 Pro（31936bb6），0.1.41 / 27 Debug，前台启动成功；用户进行界面体验验收。未提交、未推送、未发布。
