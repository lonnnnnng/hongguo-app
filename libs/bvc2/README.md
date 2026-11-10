# 原生媒体与 ByteVC2 解码库

`arm64-v8a/libhongguo_bvc2.so` 仅供 Android API24+，当前随包提供 arm64-v8a 版本。
它使用固定版本 librempeg 的 BVC2 软件解码，并通过 JNI 返回带原始 PTS 的 YUV 帧。
v0.1.41 已扩展 HTTP(S)/Range、MOV/CENC 解密、共享分段缓存和 MP4 转封装，TLS 使用固定 Mbed TLS 3.6.7；不包含 ffmpeg CLI。全部 libav* 符号隐藏，不依赖其他同名 codec 动态库。App 集成验收进度见 `docs/librempeg-media-migration.md`。

重建（NDK 28.2.13676358、Python3、Git、make、CMake、pkg-config）：

```sh
python3 tools/native/build_bvc2.py
# 可复用已经检出的同一版本源码，脚本会校验版本与工作树：
python3 tools/native/build_bvc2.py --source /path/to/librempeg --ndk /path/to/ndk/28.2.13676358
```

普通 Gradle 构建直接校验并打包此二进制，不联网编译原生依赖。
修改 JNI 后必须重建并更新 `build-manifest.json`；脚本自动完成哈希、符号隔离和动态依赖核验。
源码、构建脚本和补丁均记录 SHA-256。首次重建会下载并校验 Mbed TLS 官方源码；对应源码包可在 `vendor/mbedtls-3.6.7.tar.bz2` 提供同一归档供离线构建。
许可证及分发源码要求见根目录 `THIRD_PARTY_NOTICES.md`。
