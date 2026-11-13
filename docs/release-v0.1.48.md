# v0.1.48 发布记录

- 版本：`0.1.48` / versionCode `34`
- 包名：`com.duanju.player`
- 分支：`codex/new-api-playback`
- 基线：`0.1.47` / `ec356fb`

## 变更

- 「系列」标签只在真正的多季剧上出现：系列关系加载完成后，除当前季外还有其它季才显示；只有当前季时连同下划线指示一起隐藏，若用户正停留在系列页会自动切回选集。
- 系列关系尚未返回时按标题中的「第 N 季」或接口 `season_index` 做临时提示，避免首帧闪出一个随后消失的标签；加载失败或结果为空时同样隐藏。
- 新增 `SeriesAggregator.hasOtherSeason` 作为显隐判据，详情页与播放页共用，判定只依赖系列接口返回结果，不依赖标题文本。
- 跨季自动连播不变：仍使用同一份 `relatedSeasons` 与 `SeriesAggregator.nextSeason`，不读取标签可见性。

## 验证

- 单元测试 190 项，0 失败（9 项联网探针默认跳过），Debug Lint 0 错误（208 条警告），Debug 构建成功。
- 新增回归：`SeriesAggregatorTest.onlyCurrentSeasonMeansNotASeries`、`AsyncPageRegressionTest.singleSeasonKeepsRelatedTabHidden` / `multiSeasonKeepsRelatedTabVisible`、`PlaybackRecoveryRegressionTest.singleSeasonHidesRelatedTabOnPlayer`。
- POCO F2 Pro（arm64-v8a）真机：多季剧 `万妖图录传第十四季` 的详情页与播放页仍显示「选集 / 系列」，系列页 11 季与「当前」标记正常；单季剧 `奔头儿`（全63集）的详情页与播放页只剩「选集」，无「系列」标签与残留指示线。

## 边界

- 真机单季样本用 `奔头儿` 验证；`归路` 因设备无中文输入法无法在搜索框输入，此前已确认其系列接口只返回自身，判定信号相同。
- 系列接口失败时标签保持隐藏，用户没有「系列」入口可点，需等重试成功；自动连播失败提示逻辑不变。
- 1080p HEVC 在本机偶发 `ERROR_CODE_DECODING_FAILED (4003)`，沿用同一集一次自动重试，未宣称根因消除。
