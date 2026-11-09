# hongguo-app（红果安卓客户端）

一个**完全不依赖自建服务器**的红果短剧安卓播放器：手机直接调用红果接口（签名策略由配方选择）、
直连 CDN 下载、本地 CENC 解密、硬件解码 HEVC。出门在 4G/5G 下即可使用。

本项目于 2026-11-08 从 `lonnnnnng/duanju` 的提交 `027ce570238cf27a8c2c9a61056cc677d42c5ac3` 独立提取，源码仓库为 **私有仓库**。Android 工程直接位于根目录，包名保持 `com.duanju.player`；当前版本 `0.1.38` / `versionCode 24`。目录、签名与分发边界见 [迁移记录](docs/extraction.md)。

v0.1.38 新版接口迁移在 `codex/new-api-playback` 分支进行：完整 profile 下已在 `emulator-5554` 跑通首页、搜索、详情、在线播放、下集预取、系列和热播榜分页。当前集 Range 在线解密，下集完整缓存。所有新版业务接口现已默认使用内置完整 profile，普通构建无需额外参数；有效期与多设备并发仍取决于上游，详见[迁移与验收记录](docs/new-api-migration.md)。应用在线版本检测已移除，APK 通过本私有仓库 Release 手动分发。

自 v0.1.38 起移除在线检测更新；从本私有仓库的 Release 手动下载安装，设置页保留版本显示。以下功能/配方说明保留提取时的 v0.1.37 基线；本分支的新接口行为、首屏限制和配方边界以迁移记录为准。

---

## 1. 为什么是"零服务器"

早期方案是「服务器解密 + 拷贝封装 HLS + 手机播放」，解决了服务器实时转码卡顿的问题，
但视频数据仍要经过家里服务器（流量 + 临时磁盘 + 出门不可用）。

本版本把整条链路搬进手机：

1. **解析**：手机直接调用红果接口（`bookmall/tab` / `search/fetch-debug` /
   `multi_video_detail` / `multi_video_model`）。当前配方对首页/搜索不签名，详情/取流优先使用旧版签名。
   `HongguoSign.kt` 提供运行时签名及密钥派生，并保留固定向量回归。
2. **取流**：手机直连字节 CDN 下载原片（HEVC 1080p）。
3. **解密**：内置 FFmpegKitNext（源码自编译）执行 `-c copy -decryption_key`，
   只解密、不转码，输出本地 MP4。
4. **播放**：ExoPlayer + 硬件 HEVC 解码。

服务器（duanju Go 服务）从此只作为可选的家庭 Emby 源，与本 App 无任何关联。

## 2. 它是怎么来的（关键节点）

- 网页端卡顿 → 排查出根因：服务器低功耗 CPU 实时 HEVC→H.264 转码扛不住。
- 想做手机本地解密 → ffmpeg-kit 于 2025-01 退役、二进制全下架。
- 2026-07 原作者发布 **FFmpegKitNext**（source-only）→ 本地编译出 AAR。
- 签名算法从服务器 Go 实现 1:1 移植到 Kotlin，用**固定向量 + 真实 spade_a 样本**
  双向验证字节级一致；曾改用无签名接口，2026-11-06 的详情/取流故障后恢复旧版签名。
- 最终移除服务器依赖：剧库、搜索、封面、解析、解密全部手机直连。

> 功能清单、接口调用方式与排查手册的完整版本见 [docs/android-app.md](docs/android-app.md)；
> 本文是应用说明与构建入口。

## 3. 能力（v0.1.38）

- **首页**：官方推荐流分页（下拉刷新、上滑加载更多、断连重试），两级筛选面板（推荐/榜单/新剧/题材）。
- **搜索**：`search/fetch-debug` 关键字搜索，列表化展示（封面由逐条详情补齐），本地搜索历史。
- **详情页**：封面/标签/集数/热度/简介（可展开）、选集分页（30 集一组）、**相关**（同剧各季）。
- **播放器**：HEVC 硬解、倍速 1×–4×、静音、全屏（横屏旋转/竖屏沉浸）、进度拖拽、屏幕常亮。
  - 竖屏下播放器窗口与下方内容 **5:5** 分栏；横屏视频按画面比例收紧，尽量不留黑边。
  - 自动连播、**预加载下一集**（可关）：后台把下一集解密到本地，切集直接命中。
  - 状态行两行：当前集「进度 · 清晰度 · 文件大小」/ 下一集「预取百分比或已预载 · 清晰度 · 大小 · 耗时」。
- **缓存管理**：按剧+集缓存解密后的 MP4；**容量上限可配置**（默认 2 GB，预设 512MB–16GB + 自定义），
  超限按最近访问时间 LRU 淘汰，正在播放/刚写入的集不参与；设置页可查看占用并一键清理。
- **相关（分季）**：详情页与播放页「选集」旁新增 Tab，列出同剧各季（封面/名称/集数），点击进入对应详情。
- **其它**：播放历史续播（集数+秒数、长按删除）、当前版本显示、公共顶栏组件。
- **包体**：native 库压缩存储（`useLegacyPackaging`）+ R8/资源裁剪，APK 约 12.7 MB。

## 4. 直连使用的接口

手机直连，不经自建服务器：首页 `bookmall/tab`、搜索 `search/fetch-debug`、
详情 `multi_video_detail`（均 `version_code=65532`），取流 `multi_video_model`（必须 `74232`），
分季抓 `hongguoduanju.com/player/<seriesId>/<videoId>` 页面。新版接口替换情况见迁移记录。

接口的路径/参数/签名档位/重试规则由 `app/src/main/assets/recipes/hongguo.json`
描述（配方化，见 docs/android-app.md §2.2.2）；已内置能力范围内的变化可通过 JSON 更新，
新签名算法或媒体协议仍需更新 APK。配方从 `gh-proxy.com`、GitHub、jsDelivr、raw 多源获取，
实际可达性取决于网络。接口时效与联网验收见 [配方修复与动态扩展评估](docs/2026-11-06-recipe-hardening.md)。

参数、解析规则、分季聚合与排查手册统一维护在
**[docs/android-app.md](docs/android-app.md)**（本文件不再重复，避免两处漂移）。

## 5. 构建

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:assembleRelease     # 使用本机 keystore.properties；缺少配置时沿用原来的 debug 签名回退
```

- 环境：JDK 17、Android SDK Platform 35；Gradle 8.13 wrapper 已提供。首次构建需下载 Maven 依赖。
- FFmpegKitNext AAR 已随仓库提供（`libs/ffmpeg-kit-next-maven/`，arm64-v8a，源码编译）。
- 已知问题与修复记录：见 `docs/2026-11-06-prefetch-rate-limit.md`（预取限流）、
  `docs/2026-11-06-api-change-analysis.md`（接口变更史）。
- CI：`.github/workflows/build.yml` 只运行测试、Lint 和 Debug 构建，不创建 Release 或更新配方；发布边界见 [docs/releasing.md](docs/releasing.md)。
- 本机签名配置位于 `keystore.properties` 和 `keystore/`，均被 Git 忽略；其它机器需要自行配置。覆盖升级还需保持原签名证书。
- v0.1.38 的 APK 通过本私有仓库 Release 手动分发；App 已移除在线版本检测。配方保留原公开渠道，不向 APK 写入 GitHub 凭据。

## 6. 维护须知（上游改签名时）

参数、路径、已有签名档位和重试可通过验签配方更新；新协议、签名或密钥派生仍需宿主代码与 APK 发布。主要位置：

- `app/src/main/java/com/duanju/player/core/HongguoSign.kt`（签名 + spade_a 派生）
- `app/src/main/java/com/duanju/player/core/DirectClient.kt`（接口调用 + 参数）

当前不引入远程动态类加载，历史依据与能力边界见 [配方修复与动态扩展评估](docs/2026-11-06-recipe-hardening.md)。

回归保障：`LegacySignVectorTest` / `HongguoSignVectorTest` / `ContentKeyVectorTest`
对固定向量断言。改算法前先在服务器侧（Go 版仍可用）生成新向量替换。

依赖库：Media3 1.4（exoplayer/ui）、appcompat、recyclerview、swiperefreshlayout、
material、FFmpegKitNext 9.0.2（ffmpeg 的 .so 以 deflate 压缩存储，安装时解压）。
