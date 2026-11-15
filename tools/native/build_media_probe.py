#!/usr/bin/env python3
"""long: 隔离构建迁移原型，验证前不覆盖 APK 正在使用的原生库。"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import platform
import subprocess
import tarfile

from build_bvc2 import REVISION, ROOT, NDK_VERSION
from build_tls import build_tls, VERSION as TLS_VERSION, SHA256 as TLS_SHA256


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--android", action="store_true")
    parser.add_argument("--library", action="store_true")
    parser.add_argument("--ndk", type=Path)
    parser.add_argument("--abi", choices=("arm64-v8a", "armeabi-v7a"), default="arm64-v8a")
    options = parser.parse_args()
    source = options.source.resolve()
    revision = subprocess.check_output(["git", "-C", source, "rev-parse", "HEAD"], text=True).strip()
    if revision != REVISION or subprocess.check_output(["git", "-C", source, "status", "--porcelain"], text=True).strip():
        raise SystemExit("Expected the pinned, unmodified librempeg checkout")
    patches = sorted((ROOT / "tools/native/patches").glob("librempeg-*.patch"))
    patch_hash = hashlib.sha256(b"".join(patch.read_bytes() for patch in patches)).hexdigest()
    # long: 固定源码升级后必须换缓存目录，防止用旧 staging 却将新 revision 记录进产物。
    cache_key = hashlib.sha256(f"{revision}:{patch_hash}".encode()).hexdigest()[:12]
    base = ROOT / "app/build/media-probe" / cache_key
    staged = base / "source"
    if options.library: options.android = True
    work = base / (("android-library" if options.abi == "arm64-v8a" else "android-library-armeabi-v7a")
                   if options.library else f"android-{options.abi}" if options.android else "host")
    work.mkdir(parents=True, exist_ok=True)
    # long: patch 只应用到按哈希隔离的源码副本，既有解码器构建和上游检出保持可复现。
    if not staged.exists():
        archive = subprocess.check_output(["git", "-C", source, "archive", REVISION])
        with tarfile.open(fileobj=io.BytesIO(archive)) as content:
            content.extractall(staged, filter="data")
        for patch in patches:
            subprocess.run(["git", "apply", "--check", str(patch)], cwd=staged, check=True)
            subprocess.run(["git", "apply", str(patch)], cwd=staged, check=True)
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    ndk = (options.ndk or sdk / "ndk" / NDK_VERSION).resolve()
    triple = "armv7a-linux-androideabi24" if options.abi == "armeabi-v7a" else "aarch64-linux-android24"
    if options.android:
        properties = (ndk / "source.properties").read_text()
        if f"Pkg.Revision = {NDK_VERSION}" not in properties:
            raise SystemExit(f"Expected NDK {NDK_VERSION}")
    tool = ndk / "toolchains/llvm/prebuilt" / ("darwin-x86_64" if platform.system() == "Darwin" else "linux-x86_64") / "bin"
    tls = build_tls(ROOT / "app/build/media-probe/tls", ndk / "build/cmake/android.toolchain.cmake" if options.android else None, options.abi)
    flags = ["--disable-autodetect", "--disable-doc", "--disable-debug", "--disable-everything",
             "--disable-programs", "--enable-network", "--disable-avdevice", "--enable-avformat",
             "--enable-avfilter", "--enable-swscale", "--enable-pic", "--enable-static", "--disable-shared",
             "--enable-decoder=" + ("bvc2,vvc" if options.library else "bvc2,vvc,h264,hevc,aac"), "--enable-demuxer=mov", "--enable-muxer=mp4",
             "--enable-protocol=file,http,https,tcp,tls", "--enable-mbedtls", "--enable-gpl", "--enable-version3", "--disable-agpl",
             "--disable-avfilter-thread-frame", f"--extra-cflags=-I{tls / 'include'}", f"--extra-ldflags=-L{tls / 'lib'}"]
    if options.android:
        arm32 = options.abi == "armeabi-v7a"
        triple = "armv7a-linux-androideabi24" if arm32 else "aarch64-linux-android24"
        flags += ["--target-os=android", f"--arch={'arm' if arm32 else 'aarch64'}", "--enable-cross-compile",
                  f"--cc={tool / (triple + '-clang')}", f"--ar={tool / 'llvm-ar'}",
                  f"--ranlib={tool / 'llvm-ranlib'}", f"--strip={tool / 'llvm-strip'}"]
        if arm32:
            flags += ["--cpu=armv7-a", "--enable-neon", "--extra-cflags=-march=armv7-a -mfpu=neon -mfloat-abi=softfp -D_FILE_OFFSET_BITS=64"]
    log_path = base / (work.name + "-build.log")
    with log_path.open("w") as log:
        def run(args):
            env = dict(os.environ, PKG_CONFIG_PATH=str(tls / "lib/pkgconfig"))
            subprocess.run([str(arg) for arg in args], cwd=work, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        run([staged / "configure", *flags])
        run(["make", "-j8", "libavformat/libavformat.a", "libavcodec/libavcodec.a", "libavutil/libavutil.a", "libswscale/libswscale.a"])
        for name in ("CONFIG_AGPL", "CONFIG_AVFILTER_THREAD_FRAME"):
            if f"#define {name} 0" not in (work / "config.h").read_text():
                raise SystemExit(f"Unexpected enabled component: {name}")
        target = base / ("media-probe-android" if options.android else "media-probe")
        compiler = tool / (triple + "-clang++") if options.android else "clang++"
        link = ["-static-libstdc++", "-ldl", "-llog", "-Wl,-z,max-page-size=16384"] if options.android else (["-framework", "CoreFoundation", "-framework", "CoreVideo", "-framework", "CoreMedia"] if platform.system() == "Darwin" else ["-ldl"])
        sources = [ROOT / "tools/native/media_probe.cpp"]
        if options.library:
            target = ROOT / f"libs/bvc2/{options.abi}/libhongguo_bvc2.so"
            target.parent.mkdir(parents=True, exist_ok=True)
            sources = [ROOT / "app/src/main/cpp/bvc2_jni.cpp", ROOT / "app/src/main/cpp/media_jni.cpp"]
            link += ["-shared", "-fPIC", "-fvisibility=hidden", "-landroid", "-lEGL", "-lGLESv2",
                     "-Wl,--exclude-libs,ALL", "-Wl,-z,defs", f"-Wl,--version-script={ROOT / 'app/src/main/cpp/bvc2.exports'}"]
        run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra", "-D_FILE_OFFSET_BITS=64", f"-I{staged}", f"-I{work}", f"-I{tls / 'include'}",
             f"-I{ROOT / 'app/src/main/cpp'}", *sources,
             ROOT / "app/src/main/cpp/media_session.cpp", ROOT / "app/src/main/cpp/media_range.cpp",
             ROOT / "app/src/main/cpp/media_cache.cpp",
             work / "libavformat/libavformat.a", work / "libavcodec/libavcodec.a", work / "libswscale/libswscale.a", work / "libavutil/libavutil.a",
             tls / "lib/libmbedtls.a", tls / "lib/libmbedx509.a", tls / "lib/libmbedcrypto.a",
             *link, "-lm", "-pthread", "-o", target])
        if options.library: run([tool / "llvm-strip", "--strip-unneeded", target])
    manifest = {"revision": revision, "patchSha256": patch_hash, "configure": flags,
                "tlsVersion": TLS_VERSION, "tlsArchiveSha256": TLS_SHA256,
                "sourceSha256": {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest()
                                 for path in [ROOT / "tools/native/media_probe.cpp",
                                              *sorted((ROOT / "app/src/main/cpp").glob("media_*.*"))]},
                "binary": str(target.relative_to(ROOT)), "sha256": hashlib.sha256(target.read_bytes()).hexdigest()}
    (base / (work.name + "-manifest.json")).write_text(json.dumps(manifest, indent=2) + "\n")
    if options.library:
        symbols = subprocess.check_output([str(tool / "llvm-nm"), "-D", "--defined-only", str(target)], text=True)
        prefixes = ("JNI_OnLoad", "Java_com_duanju_player_playback_Bvc2Native_", "Java_com_duanju_player_playback_LibrempegSession_")
        if any(not line.split()[-1].startswith(prefixes) for line in symbols.splitlines() if line.strip()):
            raise SystemExit("Unexpected exported native symbol")
        needed = subprocess.check_output([str(tool / "llvm-readelf"), "-d", str(target)], text=True)
        if any(name in needed for name in ("libavcodec.so", "libavutil.so", "libavformat.so", "libmbedtls.so", "libc++_shared.so")):
            raise SystemExit("Unexpected shared media dependency")
        tracked_sources = [*sorted((ROOT / "app/src/main/cpp").glob("*")), *patches,
                           ROOT / "tools/native/build_bvc2.py", ROOT / "tools/native/build_media_probe.py", ROOT / "tools/native/build_tls.py"]
        manifest.update(source="https://github.com/librempeg/librempeg.git", ndk=NDK_VERSION, abi=options.abi, api=24,
                        sourceSha256={str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in tracked_sources if path.is_file()},
                        jniSha256=hashlib.sha256((ROOT / "app/src/main/cpp/bvc2_jni.cpp").read_bytes()).hexdigest(),
                        surfaceSha256=hashlib.sha256((ROOT / "app/src/main/cpp/bvc2_surface.h").read_bytes()).hexdigest())
        manifest["configure"] = [flag.replace(str(tool), "$NDK_TOOLCHAIN/bin").replace(str(ROOT), "$PROJECT_DIR") for flag in flags]
        manifest_path = "build-manifest.json" if options.abi == "arm64-v8a" else "build-manifest-armeabi-v7a.json"
        (ROOT / "libs/bvc2" / manifest_path).write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
