# hongguo-app

红果短剧 Android 客户端「短剧」，包名 `com.duanju.player`，源码与 Release 位于公开仓库 [`lonnnnnng/hongguo-app`](https://github.com/lonnnnnng/hongguo-app)。应用直接调用红果新版接口，不依赖自建服务。

当前版本 `0.1.73` / versionCode `59`。发布两个架构独立的正式包：`arm64-v8a` 供手机使用，`armeabi-v7a` 供 32 位投影仪/电视盒子使用；两者包名、签名与功能一致，只是原生库不同。沿用 v0.1.58 的正式签名，可直接覆盖升级；已有 v0.1.57 及以前的安装需先卸载后安装新包，卸载会清除本机应用数据。

## 下载与安装

| 设备 | 安装包 |
| --- | --- |
| 手机、平板（绝大多数 Android 设备） | `hongguo-app-v0.1.73-arm64-v8a.apk` |
| 32 位投影仪、电视盒子（如 Formovie Olaf） | `hongguo-app-v0.1.73-armeabi-v7a.apk` |

不确定架构时先装 `arm64-v8a`；系统提示「应用未安装」或解析失败再换 `armeabi-v7a`。覆盖升级需使用同一正式签名。

## 功能

- **榜单首页**：完整排行榜，分类与榜型来自接口目录（7 类、33 个入口），支持题材筛选与连续翻页。
- **搜索**：输入联想（短剧/热搜/题材/演员，250ms 防抖，手机与电视端）、连续分页、失败重试、按系列去重，展示评分、题材、热度、更新状态和简介。
- **详情与系列**：展示全部季度、每季集数与上线时间；详情页可在后台缓存全集，默认 8 个线程，支持暂停、续传和任务恢复，已缓存分集自动跳过，播放直接读取本地文件；本季播完且开启自动连播时接续下一季第 1 集。
- **缓存管理**：底部「缓存」一部剧一张卡片，查看已缓存集数、进度、速度和空间占用，点击卡片进入剧集详情，右上角图标确认删除；完成后显示最后缓存时间，进行中的任务在右侧暂停、继续或重试；自动收录旧缓存。最大下载线程数与失败自动重试次数统一在设置页调整；失败分集默认自动补试 3 次，已缓存分集不重复下载。
- **观看历史**：点击先进入剧集详情，可继续上次进度或选集，长按确认删除记录。
- **播放**：手机端普通播放页与系统小窗保持竖屏，全屏按视频展示尺寸自动选择横屏或竖屏。支持后台系统小窗（默认开启，可在设置关闭），小窗可播放/暂停，点全屏回到原播放页与进度，关闭小窗停止播放；HEVC 硬解与 ByteVC2 软解共存；当前集边播边缓存、拖动补齐缺口、下集预取、失败自动重试一次并保留进度。
- **电视/投影仪**：独立电视首页（四列完整竖版封面、筛选回显、单独刷新入口）与横屏播放控制器，支持遥控器方向键、确认键、菜单键操作。
- **设置**：自动连播、预加载下一集、默认倍速、后台小窗播放、缓存管理、最大下载线程数（1/2/4/8/12/16）、失败自动重试次数（0/1/2/3/5/10，默认 3 次）、主题模式、在线检查更新、后台缓存权限引导；设置与历史删除使用统一的深浅色弹框。

手机与电视共用接口、播放器、缓存、历史与设置代码，入口按设备 UI 模式自动选择：手机走 `MainActivity`，电视走 `TvActivity`（另注册 `LEANBACK_LAUNCHER`）。不提供手动切换按钮。

## 技术要点

- 接口、签名与本机设备身份：`app/src/main/java/com/duanju/player/core/nativeapi/`。身份首次联网注册并保存在本机，APK 不打包共享 profile。
- 媒体链路：librempeg（固定提交 `e375cbb`）+ mbedTLS `3.6.7`，通过 JNI 完成 Range 读取、CENC 解密、MP4 转封装与缓存；原生库按 ABI 存放在 `libs/bvc2/<abi>/`。
- 设置页版本行和电视设置可检查公开 GitHub Release；按设备 ABI 下载对应 APK，接口路径和签名随 APK 维护。

## 构建

需要 JDK 17、Android SDK Platform 35（`compileSdk 35`、`minSdk 24`、`targetSdk 34`）。

```sh
# 测试、Lint、Debug 构建
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug

# 正式包（需要本机 keystore.properties 与 keystore/）
./gradlew :app:assembleRelease
```

输出：Debug 为 `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` 与 `app-armeabi-v7a-debug.apk`；Release 为 `app/build/outputs/apk/release/app-arm64-v8a-release.apk` 与 `app-armeabi-v7a-release.apk`。签名材料不提交，缺失时 `verifyReleaseSigning` 会中止 Release 构建。

仅在修改原生媒体代码后才需要重建 `.so`（NDK `28.2.13676358`）：

```sh
python3 tools/native/build_bvc2.py --abi arm64-v8a --source <librempeg 源码目录>
python3 tools/native/build_bvc2.py --abi armeabi-v7a --source <librempeg 源码目录>
```

## 发布

只有用户明确要求“发版 / 发布”时，协作者才调用唯一的 `release.yml` 工作流；普通提交、推送、标签和 PR 均不启动 Actions。

```sh
gh workflow run release.yml --repo lonnnnnng/hongguo-app --ref main
```

流水线读取最新 `main`，使用 Gradle 缓存编译两个正式签名 APK，并创建 Release、上传 APK、许可证和 SHA-256 清单。发布不运行单测、Lint 或 Debug 构建，也不重复本地构建。新的正式签名已配置到 Actions Secrets，细节见 [构建与分发](docs/releasing.md)。

## 文档

| 文档 | 内容 |
| --- | --- |
| [接口与签名](docs/api.md) | 当前端点、签名、设备身份与错误分类 |
| [技术架构](docs/architecture.md) | 模块划分、数据流、播放管线与构建校验 |
| [路线图](docs/roadmap.md) | 功能状态、已知问题、近期计划与验收标准 |
| [媒体链路](docs/playback-media-pipeline.md) | Range/CENC、缓存 MP4、librempeg 职责 |
| [电视端](docs/television.md) | 电视/投影仪布局、遥控器映射与验证 |
| [榜单首页](docs/ranking-home.md) | 首页结构、接口入口与验收数据 |
| [题材筛选](docs/ranking-filters.md) | 分类/榜型目录与筛选规则 |
| [搜索分页](docs/search-pagination.md) | 分页、重试与去重边界 |
| [guoapp 迁移](docs/guoapp-migration.md) | 签名移植与开发验收记录 |
| [构建与分发](docs/releasing.md) | 签名、CI、发布流程 |
| [最新发布记录](docs/release-v0.1.73.md) | v0.1.73 按视频尺寸切换全屏方向 |
| [历史发布记录](docs/releases-history.md) | v0.1.38–v0.1.73 变更脉络 |
| [源码重建](SOURCE_BUILD.md) | 从源码包重建原生库与 APK |
| [第三方许可](THIRD_PARTY_NOTICES.md) | GPL/Apache/mbedTLS 声明 |

## 已知边界

- ARM32 ByteVC2 软解的长时性能、发热与内存占用尚未专项验收；当前投影仪实测为 HEVC 硬解。
- 个别 1080p HEVC 流可能触发解码失败（`4003`），沿用同集一次自动重试。
- Google Play TV 上架所需的横幅规范与设备/遥控器兼容认证未完成。

长时间锁屏缓存：在「设置 → 后台缓存」允许不受电池优化限制，并允许缓存通知。部分厂商还需在系统电池管理中允许后台运行。
