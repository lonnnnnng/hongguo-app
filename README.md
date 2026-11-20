# hongguo-app

红果短剧 Android 客户端「短剧」，包名 `com.duanju.player`，源码仓库 `lonnnnnng/hongguo-app` 保持私有。应用直接调用红果新版接口，不依赖自建服务。

当前版本 `0.1.53` / versionCode `39`。发布两个架构独立的正式包：`arm64-v8a` 供手机使用，`armeabi-v7a` 供 32 位投影仪/电视盒子使用；两者包名、签名与功能一致，只是原生库不同。v0.1.53 更换正式签名，旧签名安装需先卸载后安装，卸载会清除本机应用数据。

## 下载与安装

| 设备 | 安装包 |
| --- | --- |
| 手机、平板（绝大多数 Android 设备） | `hongguo-app-v0.1.53-arm64-v8a.apk` |
| 32 位投影仪、电视盒子（如 Formovie Olaf） | `hongguo-app-v0.1.53-armeabi-v7a.apk` |

不确定架构时先装 `arm64-v8a`；系统提示「应用未安装」或解析失败再换 `armeabi-v7a`。覆盖升级需使用同一正式签名。

## 功能

- **榜单首页**：完整排行榜，分类与榜型来自接口目录（7 类、33 个入口），支持题材筛选与连续翻页。
- **搜索**：输入联想（短剧/热搜/题材/演员，250ms 防抖，手机与电视端）、连续分页、失败重试、按系列去重，展示评分、题材、热度、更新状态和简介。
- **详情与系列**：展示全部季度、每季集数与上线时间；本季播完且开启自动连播时接续下一季第 1 集。
- **播放**：HEVC 硬解与 ByteVC2 软解共存；当前集边播边缓存、拖动补齐缺口、下集预取、失败自动重试一次并保留进度。
- **电视/投影仪**：独立电视首页（四列完整竖版封面、筛选回显、单独刷新入口）与横屏播放控制器，支持遥控器方向键、确认键、菜单键操作。
- **设置**：自动连播、预加载下一集、默认倍速、缓存上限、缓存清理、主题模式。

手机与电视共用接口、播放器、缓存、历史与设置代码，入口按设备 UI 模式自动选择：手机走 `MainActivity`，电视走 `TvActivity`（另注册 `LEANBACK_LAUNCHER`）。不提供手动切换按钮。

## 技术要点

- 接口、签名与本机设备身份：`app/src/main/java/com/duanju/player/core/nativeapi/`。身份首次联网注册并保存在本机，APK 不打包共享 profile。
- 媒体链路：librempeg（固定提交 `e375cbb`）+ mbedTLS `3.6.7`，通过 JNI 完成 Range 读取、CENC 解密、MP4 转封装与缓存；原生库按 ABI 存放在 `libs/bvc2/<abi>/`。
- 应用已移除在线版本检测与接口配方，接口路径和签名随 APK 维护；APK 从私有 Release 手动下载。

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

发布到私有仓库 Release，包含两个架构的正式签名 APK、许可证与 SHA-256 清单。源码不随 Release 打包，需要时按同一 tag 从私有仓库 `git archive` 取得。发布工具要求 Python 3.12+、Git、Android Build Tools 36.0.0：

```sh
python3 -m unittest discover -s tools -p 'test_release.py' -v
python3 tools/release.py check
python3 tools/release.py build
python3 tools/release.py package --output app/build/releases/vX
python3 tools/release.py verify --assets app/build/releases/vX
```

CI 对 `main`、`codex/**` 和 PR 只执行单测、Lint、Debug 构建与发布工具测试，不创建 Release。细节见 [构建与分发](docs/releasing.md)。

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
| [最新发布记录](docs/release-v0.1.53.md) | v0.1.53 播放恢复与页面状态修复 |
| [历史发布记录](docs/releases-history.md) | v0.1.38–v0.1.52 变更脉络 |
| [源码重建](SOURCE_BUILD.md) | 从源码包重建原生库与 APK |
| [第三方许可](THIRD_PARTY_NOTICES.md) | GPL/Apache/mbedTLS 声明 |

## 已知边界

- ARM32 ByteVC2 软解的长时性能、发热与内存占用尚未专项验收；当前投影仪实测为 HEVC 硬解。
- 个别 1080p HEVC 流可能触发解码失败（`4003`），沿用同集一次自动重试。
- Google Play TV 上架所需的横幅规范与设备/遥控器兼容认证未完成。
