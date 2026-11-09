# 旧 duanju 安卓播放历史复核

日期：2026-11-09。目标是找回旧项目修复播放及预下载的具体方案，并评估如何让当前 ByteVC2 资源可播放。

## 获取范围

已将 `https://github.com/lonnnnnng/duanju.git` 完整克隆到本项目的 `duanju/`。
非浅克隆，HEAD 为 `027ce570238cf27a8c2c9a61056cc677d42c5ac3`（v0.1.37）。
覆盖全部 102 个可达提交、38 个标签及 4 个远端分支：

- `main`：98 个提交。
- `codex/android-playback-stability` 与 `feat/ui-cinema-noir` 均已包含在 main。
- `feat/android-ffmpeg-stream` 有 4 个未合入 main 的提交：`a91cd1a`、`08cf9f6`、`9492a83`、`f289678`。

所有提交均检查了说明和变更文件清单，相关播放、编码、取流、预取、库变更进一步检查 diff。
还扫描了全部历史中的 248 个 Kotlin/Java/Gradle 源码 blob，以及 FFmpeg AAR 的 3 个历史版本。
这不等于逐行审计全部 Go/Web/UI 源码。完整提交索引见文末；包含变更路径的本地记录为
`app/build/diagnostics-redmi/duanju-all-commits.txt`。

## 用户记忆对应的修复

确实存在编码相关修复：
[4c8bd18（2026-10-27）](https://github.com/lonnnnnng/duanju/commit/4c8bd183207ff7e14fd458a66368856d4889f53d)，
标题为“取流改用无签名开放接口并提升版本号获取 HEVC”。

它将签名 POST `/novel/player/multi_video_model/v1/` 改为 GET
`/reading/bookapi/video_tab/multi_video_model/v/`，设置 `version_code=74232`、
`video_platform=1024`、`need_all_video_definition=1`，让当时服务端返回 HEVC。
该提交前后均保留 `if (codec.contains("bytevc2")) continue`；未添加 ByteVC2 解码器。
提交文案把 ByteVC2 称为 H.266，此处仅引用历史行为，不把两者当成可直接互换的标准码流。

后续 `dd583ab` 为这条 GET 接口补旧签名；`3e98fa0` 和 `f2fa2f6` 将请求、签名、重试迁入配方。
到 v0.1.37，旧代码仍然排除 ByteVC2，没有兼容档时明确失败。

源码依据：

- `duanju/android/app/src/main/java/com/duanju/player/core/DirectClient.kt:177`：编码选择。
- 同文件 `:223`：FFmpeg 下载/解密参数，`-map 0:v:0 -map 0:a:0? -c copy`。
- `duanju/android/app/src/main/assets/recipes/hongguo.json:138`：GET 取流配方。

## 播放与预下载演进

| 提交 | 具体变化 | 与本次 ByteVC2 的关系 |
|---|---|---|
| `dade4b7` | 最早安卓通过自建服务器提供的 HLS 播放 | 服务端选流同样跳过 ByteVC2 |
| `4e44338`、`5a58a39` | 手机签名直连 API/CDN，FFmpegKit 整集解密，Media3 播本地 MP4 | 引入的是解密/转封装；`-c copy` 未转换视频编码 |
| `23f309b`、`1651a6d`、`1b6fb0f` | HTTPS/OpenSSL、系统 CA、Java 下载回退的修复与收敛 | 修复取流网络，不是新增解码器 |
| `4c8bd18` | 换 GET 接口及版本参数，取得 HEVC | 找到的历史编码问题修复 |
| `6de4363` | 后台完整下载并解密下一集，切集可命中本地 MP4 | 当前/下集复用同一媒体选择和 FFmpeg 路径 |
| `f4d1bda` | 容量上限、LRU、缓存管理 | 存储管理 |
| `7182352` | 真实尺寸预探测、切集保持比例、首帧后隐藏 loading | 修复切集跳高度/闪画面，不是解码支持 |
| `3738084` | 缓存优先、离线起播、generation 隔离；取消 native、独立临时文件、原子发布；去掉预取接管的 60 秒超时逃逸 | 避免串集和并发写坏缓存 |
| `8b91bb4` | 前后台暂停行为 | 避免后台准备完成后起播 |
| `b4bef0c` | 预取复用分集列表、重试恢复 | 减少重复 API 请求 |
| `f2fa2f6` | 统一请求预算，去掉整任务即时重复重试，临时故障有限延迟恢复 | 改善请求容错，无编码变化 |

旧主线实际链路：

```text
已有完整缓存 → 本地 MP4 → Media3 → Android HEVC 解码器
无缓存 → 详情/取流 → CDN → FFmpeg 解密并 -c copy → 完整 MP4 → Media3
预取下集 → 同一详情/取流与 FFmpeg 路径 → 独立 tmp → 成功后原子发布 MP4
```

现在当前集采用 Range 在线解密，下集仍完整落盘，但两者都使用 `NativeRemoteVideo/NativeMediaCrypto`。
取消、代次隔离、独立临时文件和缓存保护保留。更换成旧版整集 FFmpeg 链路本身不会增加 ByteVC2 解码能力。

未合并的流式试验：`a91cd1a` 是 FFmpeg 解密后写 fMP4/TCP 或本地 HLS，仍 `-c copy`；
`08cf9f6` 处理 HLS ENDLIST 与时长，`f289678` 的真机样本是 HEVC。
该分支早于下集预取与后续取消保护，不是现成的 ByteVC2 修复。

## 原生库和服务端交叉核验

安卓始终使用 Media3 1.4.1 和 FFmpegKitNext 9.0.2；未发现 ByteVC2 SDK、视频软解 Renderer 或对应 JNI 接入。
FFmpeg AAR 的三版更新集中在 OpenSSL/CA；最后一次替换只改变 `libavformat.so`，`libavcodec.so` 不变。
AAR 中存在标准 VVC 解码代码，但没有证据表明它能处理 `bvc2`。

服务端旧链路也在 `provider_hongguo_native_media.go:77` 过滤 ByteVC2。
普通网页播放的 `libx264` 参数代表输出 H.264，不能证明输入解码器能读取 ByteVC2。
官网另有 H.264 DASH 来源，但历史文档只验证前几集；未验证它能提供这次的 48、49 集。

## 2026-11-09 实际接口复查

在 Mac 用本项目已构建的签名实现发送请求，仅记录响应状态与编码摘要：

1. 旧 GET 路径、74232、video_platform=1024：48、49 集各 2 次旧签名、1 次无签名，均为 HTTP 200、0 字节。
   使用旧版完整设备参数模板，device_id/iid 取当前用户授权内置 profile；未声称复用了当年旧安装的随机身份。
   本次未取得模型，不能认定旧接口已永久失效，也不能说它已恢复 HEVC。
2. 新主接口只将 `use_os_player` 从 false 改为 true 做对照：两集两种设置均业务码0、模型status10，
   360p/480p/540p/720p/1080p 全部 ByteVC2。
3. 前轮已实测的新主接口、`multi_video_model → fplay` 也全部 ByteVC2。

本地证据：`app/build/diagnostics-redmi/probe/old-endpoint-summary.json`、`os-player-summary.json`。
这些结果覆盖本次所测身份/参数，不能推断上游所有请求组合都不存在其他编码。

## 真正支持现有资源的方向

过滤唯一资源不能满足播放目标。新增发现是 [librempeg](https://github.com/librempeg/librempeg) 中有专门的 BVC2 支持：

- 本次检出的源码：`e375cbb14fc3ba0ce86703465b441b891270d599`。
- `libavformat/isom_tags.c:311`：`bvc2` → `AV_CODEC_ID_BVC2`。
- `libavcodec/vvc/dec.c:1348`：独立 `ff_bvc2_decoder` 注册，与普通 VVC decoder 区分。
- `Changelog` 的 8.1 部分列出 `bvc2 video decoder`。

Mac 上已用本项目的 `NativeRemoteVideo` 下载/解密两集完整 1080p 样本，然后用该源码编译的工具
执行 `-xerror -threads 4 -map 0:v:0 -an -c:v wrapped_avframe -f null -`：

| 样本 | 尺寸 | 视频时长 | 完整输出帧数 | 解码耗时 | 结果 |
|---|---|---|---|---|---|
| 第 48 集 | 1920×1080 | 60.233333 秒 | 1807 | 5.525 秒 | exit 0，无错误 |
| 第 49 集 | 1920×1080 | 69.8 秒 | 2094 | 8.111 秒 | exit 0，无错误 |

输出帧数与 MP4 的 `nb_frames` 一致；还从第 48 集导出第 3 秒附近的实际画面，肉眼确认正常。
因此已有真实样本证据证明这两集能被 BVC2 解码器完整解码，不再仅是候选依赖。
本机原有 FFmpeg 只识别出 `bvc2` 视频标记而没有对应 codec_name。
随后用 NDK 28.2.13676358 交叉编译 Android arm64/API24 命令行工具，在 Redmi Note 8 Pro
（Android16，serial=`wsvwypiz7xwslvl7`）运行同样的 4 线程纯视频解码：

| 样本 | 完整输出帧数 | 手机实耗 | 工具报告速度 | 结果 |
|---|---|---|---|---|
| 第 48 集 | 1807 | 27.505 秒 | 2.22×实时 | exit 0，无错误 |
| 第 49 集 | 2094 | 36.962 秒 | 1.90×实时 | exit 0，无错误 |

测试读取独立目录 `/data/local/tmp/hongguo-bvc2-probe-20261109/` 的完整解密 MP4，
未重装 App、未读取或清理 App 私有缓存、未更换其播放器。
输出为 null sink，验证真实视频解码及帧数，不包含网络、屏幕渲染或音画同步成本。
短样本超过实时速度支持继续做软解集成，但不能据此宣称 App 已可播、4×倍速可持续、
或长期热降频/功耗已经通过。手机证据为 `redmi-bvc2-episode{48,49}-{decode.log,result.json}`。

最小构建需同时启用 `bvc2,vvc`：该版本 BVC2 复用 VVC 的 ARM 优化对象，单独启用 BVC2 时
会缺失 `_ff_vvc_dsp_init_aarch64`。测试用命令行工具在独立 build 目录编译，不替换项目的 FFmpegKit。
命令行工具要求 `--enable-agpl`；库/最终集成的许可证、版本固定和来源清单需按实际构建配置处理。
源码许可文件已读取，本轮只本地实验、未分发这些二进制。

证据为 `app/build/diagnostics-redmi/librempeg-episode{48,49}-{probe.json,decode.log,result.json}`
和 `episode48-decoded.png`。

建议首先验证 ByteVC2 的 MP4 轨道识别、软件视频解码和视频送帧链路，继续复用当前解密与整集预取。
HEVC 保留在线硬解；ByteVC2 在线与缓存播放均交给对应软解链路。
下集仍保存完整解密后的原编码 MP4，切集时按编码选择播放器，避免把预下载改成必须转码。
独立软解实现后，原编码成品即可作为缓存；只有选择转码方案时才需等转码完成再发布缓存。
手机本地软解后硬编为兼容 MP4 是另一个可研究方案，但本轮未验证硬编吞吐、质量和耗电，
不预设它优于直接软解。

接入不能仅设置 `MediaCodec` 或替换四字符编码标签：现有 Media3 根本没有解析出 BVC2 视频轨道，
需要同时解决容器识别、视频样本交付、解码输出渲染，再复验首帧、seek、同步、缓存连播与取消。

本轮不修改 App 播放策略，不加入过滤，不触发发布；旧库保留原样用于对照。

## 全部提交索引

以下按所有 refs 的 Git 历史顺序列出 102 个提交；分支独有提交也在其中。

| 提交 | 日期 | 说明 |
|---|---|---|
| `4cea69a` | 2026-10-14 | 创建短剧应用并统一新名称 |
| `2bd45c5` | 2026-10-14 | 将默认下载目录改为英文并新增服务管理命令 |
| `8943266` | 2026-10-14 | 新增 Linux 一键安装脚本 |
| `4f908e5` | 2026-10-14 | 修复安装器的 Release 信息解析 |
| `ec19648` | 2026-10-14 | 校验安装后的目标版本并支持自定义端口 |
| `63a2953` | 2026-10-14 | 保留升级时媒体目录权限 |
| `7643fe2` | 2026-10-14 | 新增 Emby 媒体目录权限配置流程 |
| `492791d` | 2026-10-15 | 修复官网播放接口并支持分离音视频播放与下载 |
| `4399396` | 2026-10-16 | 改用预加载接口恢复后续分集播放 |
| `fbc004a` | 2026-10-16 | 增加仅手动触发的多平台发版流水线 |
| `eb43b15` | 2026-10-16 | 修复在线播放持续缓冲自动恢复 |
| `fa8697b` | 2026-10-16 | 修复发布测试的时区差异与预缓存时序 |
| `e8bc6c0` | 2026-10-17 | 支持已合并全集直接入库 Emby 并保障自动同步补扫 |
| `0889e65` | 2026-10-17 | 合并远端播放修复与手动发版流程 |
| `ee616df` | 2026-10-17 | 完善磁盘保护与 Emby 入库确认 |
| `fb18d2a` | 2026-10-17 | 支持按剧自动合并并缓存 Emby 全集校验结果 |
| `c5e415e` | 2026-10-18 | 移除登录和用户管理，改为局域网直接使用 |
| `56c215c` | 2026-10-22 | fix: 修复红果新版播放签名导致的取流失败 |
| `4e06e81` | 2026-10-22 | fix: 修复红果官网搜索页改版导致的联网搜索失败 |
| `2f91f5d` | 2026-10-22 | docs: 补充联网搜索修复报告 |
| `c12a4b0` | 2026-10-25 | feat: 新增原生 App 直连播放解析接口 |
| `dade4b7` | 2026-10-25 | feat: 新增原生播放透传接口与安卓播放器脚手架 |
| `3140f95` | 2026-10-25 | feat(android): 播放状态监听与实时进度显示 |
| `7e06ce3` | 2026-10-25 | feat(android): 增加剧库列表、封面与选集界面 |
| `22b97aa` | 2026-10-25 | feat(android): 自动连播下一集 |
| `d7b4bb6` | 2026-10-25 | feat(android): 播放进度续播与选集列表重设计 |
| `0e7af69` | 2026-10-25 | feat(android): 三栏导航、历史与设置、播放器自定义控件与全屏 |
| `5e80769` | 2026-10-25 | feat(android): 剧集加载改为播放窗口内的加载动画 |
| `1cc6828` | 2026-10-25 | feat(android): 自定义 Media3 控制器与真正的沉浸式全屏 |
| `e56d939` | 2026-10-25 | feat(android): 全屏顶部导航栏（返回+剧集名+第几集） |
| `cc96701` | 2026-10-25 | feat(android): 全屏导航栏自动隐藏与返回图标、剧集名拼接 |
| `224c2d4` | 2026-10-25 | feat(android): 全屏切集不弹出控制器，仅手动点屏显示 |
| `1faf218` | 2026-10-25 | feat(android): 常亮、下拉刷新与上滑加载更多、服务端搜索 |
| `6401a7a` | 2026-10-25 | docs(android): 应用说明文档；应用更名“短剧”并开启 R8 打包 |
| `8e47e8f` | 2026-10-25 | perf(hongguo): 透传播放改为渐进式 HLS，切集不再整集下载 |
| `4e44338` | 2026-10-25 | feat(android): 零服务器直连——本地签名解析+FFmpegKitNext 本地解密 |
| `5a58a39` | 2026-10-25 | feat(android): 全面转为准服务器直连——移除服务器依赖，内置官方签名与本地解密 |
| `23f309b` | 2026-10-26 | fix(android): 修复直连列表字段与手机ffmpeg网络问题，全链路真机跑通 |
| `1651a6d` | 2026-10-26 | fix(android): ffmpeg直连优先+Java下载回退，附路径判定日志 |
| `1b6fb0f` | 2026-10-26 | fix(android): 重编FFmpegKitNext openssl指向系统CA，ffmpeg直连CDN彻底修复 |
| `39b97f7` | 2026-10-26 | chore(android): 清理设置页残留的服务器地址与直连开关 |
| `e36baa5` | 2026-10-26 | chore(android): 移除已废弃的直连开关持久化 |
| `ec108a8` | 2026-10-26 | docs: 安卓App直连方案与踩坑总结 |
| `ea817ea` | 2026-10-26 | feat(android): 搜索对齐服务器web端逻辑（官网接口+UA/Referer+三次重试） |
| `08837b4` | 2026-10-27 | feat(android): 首页/搜索/详情/播放/历史/设置按红果风格重做 |
| `4c8bd18` | 2026-10-27 | fix(android): 取流改用无签名开放接口并提升版本号获取 HEVC |
| `a178a0b` | 2026-10-27 | feat(android): 搜索结果列表化并新增首页两级筛选面板 |
| `59d90ec` | 2026-10-27 | feat(android): 新增手动检查更新、应用图标，并统一 Web 与安卓发版 |
| `f6d4514` | 2026-10-27 | chore(ci): 升级 setup-java 到 v5 消除弃用警告 |
| `a91cd1a` | 2026-10-27 | feat(android): 试验边下边播（fMP4 over TCP / 本地 HLS） |
| `08cf9f6` | 2026-10-27 | fix(android): HLS 起播前等待 ENDLIST，修复播放时长持续变化 |
| `9492a83` | 2026-10-27 | docs: 补充 Web 与 Android 远程接口及实现对比 |
| `f289678` | 2026-10-27 | docs: 新增安卓三种播放方式对比（整集下载 / fMP4 over TCP / 本地 HLS） |
| `48936b6` | 2026-10-28 | fix(android): 播放器仅在触摸时显示控制器，并按画面比例收紧黑边 |
| `6de4363` | 2026-10-28 | feat(android): 播放时后台预取下一集，切集直接命中缓存 |
| `f4d1bda` | 2026-10-28 | feat(android): 播放缓存按容量上限 LRU 清理，并提供占用查看与手动清理 |
| `87c7733` | 2026-10-28 | fix(android): 详情接口偶发空数据时重试，并统一分集请求参数 |
| `41c977c` | 2026-10-28 | chore(release): APK 体积压缩到 12.7MB，支持仅重建安卓的发版模式 |
| `2ad26df` | 2026-10-28 | feat(android): 新增公共顶栏组件，播放页显示下载大小与下一集预取状态 |
| `ec6e2e0` | 2026-10-28 | feat(android): 详情页/播放页新增「相关」分季列表，播放器竖屏改为 5:5 分栏 |
| `533257b` | 2026-10-29 | docs: 拆分安卓与 Web 端文档，补充安卓功能与接口清单 |
| `e6fed08` | 2026-10-29 | feat(android): 按 Cinema Noir 原型重设计 UI 并修复两处 bug |
| `06bafe4` | 2026-10-29 | fix(android): 修复竞态、线程泄漏与历史数据兼容问题 |
| `e8c7f33` | 2026-10-29 | style(android): 搜索历史改为词云 chips 并补齐空态 |
| `816ebce` | 2026-10-29 | fix(android): 控制器底部按钮改为 AppCompatButton 避免 Material 主题替换导致字形变形 |
| `c121de8` | 2026-10-29 | feat(android): 新增主题模式设置（跟随系统/深色/浅色）并实现浅色主题 |
| `ad95c43` | 2026-10-29 | fix(android): 修复设置页主题模式行嵌进缓存上限行的布局错误 |
| `9770092` | 2026-10-29 | Merge feat/ui-cinema-noir: Cinema Noir/Day 主题、UI 重设计、隐藏 bug 修复与主题模式设置 |
| `d670d4f` | 2026-10-29 | chore(android): 版本升至 v0.1.24 (versionCode 10) |
| `0838c88` | 2026-10-29 | fix(android): 播放器控件可读性、原生播放键、图标化按钮与全屏退出布局 |
| `7182352` | 2026-10-29 | fix(android): 播放器切集不再跳高度、状态行固定两行、Tab 高亮随选中项 |
| `99df5dd` | 2026-10-29 | fix(android): 状态行临时提示也保持两行，消除 2dp 高度跳动 |
| `dcab0b2` | 2026-10-29 | style(android): 首页去掉 logo 图标，搜索栏占满整行 |
| `9e32580` | 2026-10-29 | feat(android): 播放状态行展示缓存与解析下载过程，自动连播开关移到 tab 行 |
| `2a0395d` | 2026-10-29 | fix(android): 修正全屏进入/退出图标矢量路径 |
| `eef19f6` | 2026-10-29 | Merge feat/ui-cinema-noir: 播放器状态行/缓存提示、Tab 高亮、全屏图标与首页搜索栏优化 |
| `dd02fab` | 2026-10-29 | chore(android): 版本升至 v0.1.25 (versionCode 11) |
| `3738084` | 2026-10-31 | fix(android): 修复切集续播、下载取消与缓存并发问题 |
| `16c8229` | 2026-10-31 | chore(android): 版本升至 v0.1.26 (versionCode 12) |
| `d7f5468` | 2026-11-01 | 优化 Web 页面安全头并清理死代码 |
| `bc1bc9f` | 2026-11-01 | 重构 Web 设置页面并移除目录选择功能 |
| `a0f7b06` | 2026-11-01 | 整理设置页并发布 v0.1.28 |
| `94a86cd` | 2026-11-01 | 发布 v0.1.29 并移除下载应用更新 |
| `759a583` | 2026-11-01 | docs(android): 记录剧集发布时间调查结论与备选方案 |
| `a76718c` | 2026-11-01 | 拆分设置导航并精简项目文档 |
| `8b91bb4` | 2026-11-03 | 优化安卓播放器后台行为并缓存首页数据 |
| `a8ac11e` | 2026-11-03 | 修正播放器控制按钮对齐和尺寸 |
| `99e6868` | 2026-11-03 | 统一播放器五个控制按钮尺寸和对齐 |
| `cd86fe5` | 2026-11-03 | 修复播放器底栏显示并收窄高度 |
| `0cc08f5` | 2026-11-03 | 移除首页持久缓存并修复页面恢复行为 |
| `dd583ab` | 2026-11-06 | fix(android): 详情与取流接口补旧版签名，修复空响应 |
| `4582fc6` | 2026-11-06 | chore(android): 版本升至 v0.1.36 (versionCode 22) |
| `3e98fa0` | 2026-11-06 | feat(android): 接口配方化（L1）与具名签名原语（L2） |
| `b0781bf` | 2026-11-06 | feat(android): 接口配方支持远程下发（ECDSA 验签 + 版本单调） |
| `31ff868` | 2026-11-06 | feat(android): 配方与检查更新支持 GitHub 加速地址 |
| `1613619` | 2026-11-06 | fix(android): 空响应先在同档退避重试，再切换签名档位 |
| `d67648c` | 2026-11-06 | chore(android): 升级 AGP 8.13.2、修掉 Kotlin 弃用告警，并调优取流重试 |
| `b4bef0c` | 2026-11-06 | fix(android): 预取下一集复用分集列表并整任务重试 |
| `9c80f4f` | 2026-11-06 | chore(android): 播放/预取失败时记录具体原因 |
| `0206145` | 2026-11-06 | docs: 记录预取限流问题的复现、根因与验证 |
| `f2fa2f6` | 2026-11-07 | fix: 修复接口配方容错并统一安卓页面交互 |
| `027ce57` | 2026-11-07 | chore(android): 版本升至 v0.1.37 (versionCode 23) |
