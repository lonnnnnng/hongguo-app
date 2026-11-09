# v0.1.38 发布记录

- 日期：2026-11-09（北京时间）。
- 发布仓库：私有 `lonnnnnng/hongguo-app`；分支 `codex/new-api-playback`。
- 版本：0.1.38 / versionCode 24；包名 `com.duanju.player`。

## 变更

新版首页、搜索、详情、系列和热播榜接口统一使用内置完整 profile，签名按每次请求生成。
当前集 Range 在线解密，下集完整预取到缓存，自动连播优先读本地 MP4。
修复禁播/缺集造成的集号错位、榜单分页上下文和连续排名，以及预取取消/超时发布残片的问题。

从本版起删除在线版本检查、更新弹窗、下载跳转和旧 GitHub latest 请求，设置页仅显示版本。
APK 从私有 Release 手动下载安装；旧接口配方更新与版本检查是独立功能，本轮保留配方通道。

## 构建检查

执行 `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:lintRelease :app:assembleRelease`：
单测 115 项，114 通过、1 项真实接口测试默认跳过；两种 Lint 均 0 错误、194 警告。
Release 已经过 R8/资源裁剪，内置 profile 与源码配置逐字节一致，DEX 中旧版本检查端点及类均不存在。

Release APK 大小 14,287,699 字节，SHA-256：
`e500a3ae70f670b22c70212399116961b846032adb1b167862e6a3b2face32dc`。
正式签名证书 SHA-256 与公开 v0.1.37 一致：
`660d706e5c983117554f75a3a540cab5abb905c5f740876314575c754a6a28f6`。

独立 AVD `Hongguo_Release_API35` 已从公开 v0.1.37 成功覆盖升级至本版；原 Debug AVD 数据保留。
网络 VALIDATED 后，正式版首页、搜索、详情均返回内容；设置页 v0.1.38 行不可点击。
后续播放验收改用用户指定的 `emulator-5556`，避免与其他任务的 emulator-5554 冲突。
正式版《锦衣夜行》第 1 集在线播放出帧并持续前进，第 2 集 7.3 MB 在约 30.6 秒完成预取；
手动切到第 2 集后实际画面与进度正常，并继续预取第 3 集。Release 使用独立缓存为空的 AVD，
不是之前 Debug 缓存的复用。切集时 XML dump 无法等待空闲，该步采用实时截图，不使用旧 XML。

构建期间一次额外 Gradle clean 清除了旧 app/build 验收截图与日志；旧文档里的观察仍为历史记录，
对应旧本地文件已不保留。本次制品、检查摘要和新验收证据重建于 `app/build/release-v0.1.38/`。

## 安装与源码

Release 同时附 APK、对应源码归档与 SHA256SUMS。使用已有相同正式签名版本可覆盖安装，
不会要求修改包名或签名。Debug 签名安装不能直接覆盖为正式签名，应使用独立测试环境。
源码归档包含 Gradle wrapper、构建文件、必要库、配置和许可证，不包含 keystore、私钥、
构建缓存或抓包。Android SDK/JDK 与构建方式见根 README 和 docs/releasing.md。
共享 profile 可由 APK/源码接收者读取，长期有效性与更多设备并发仍取决于上游。
