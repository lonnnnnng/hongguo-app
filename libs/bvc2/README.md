# ByteVC2 视频解码库

`arm64-v8a/libhongguo_bvc2.so` 仅供 Android API24+，与本项目已有 FFmpegKit 的 arm64 支持范围一致。
它使用固定版本 librempeg 的 BVC2 软件解码，并通过 JNI 返回带原始 PTS 的 YUV 帧。
不访问网络，不解密媒体，不包含 ffmpeg CLI。全部 libav* 符号隐藏，不依赖其他同名 codec 动态库。

重建（NDK 28.2.13676358、Python3、Git、make）：

```sh
python3 tools/native/build_bvc2.py
# 可复用已经检出的同一版本源码，脚本会校验版本与工作树：
python3 tools/native/build_bvc2.py --source /path/to/librempeg --ndk /path/to/ndk/28.2.13676358
```

普通 Gradle 构建直接校验并打包此二进制，不联网编译原生依赖。
修改 JNI 后必须重建并更新 `build-manifest.json`；脚本自动完成哈希、符号隔离和动态依赖核验。
许可证及分发源码要求见根目录 `THIRD_PARTY_NOTICES.md`。
