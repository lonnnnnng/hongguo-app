#!/usr/bin/env python3
"""long: 固定来源编译独立 BVC2 JNI；普通 Gradle 构建使用校验过的随仓库二进制。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[2]
REVISION = "e375cbb14fc3ba0ce86703465b441b891270d599"
NDK_VERSION = "28.2.13676358"


def run(args, cwd, log):
    subprocess.run([str(arg) for arg in args], cwd=cwd, stdout=log, stderr=subprocess.STDOUT, check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path)
    parser.add_argument("--ndk", type=Path)
    options = parser.parse_args()
    base = ROOT / "app/build/bvc2-native"
    base.mkdir(parents=True, exist_ok=True)
    source = options.source or base / "librempeg"
    if not source.exists():
        subprocess.run(["git", "init", str(source)], check=True)
        subprocess.run(["git", "-C", str(source), "fetch", "--depth", "1",
                        "https://github.com/librempeg/librempeg.git", REVISION], check=True)
        subprocess.run(["git", "-C", str(source), "checkout", "--detach", "FETCH_HEAD"], check=True)
    source = source.resolve()
    actual = subprocess.check_output(["git", "-C", str(source), "rev-parse", "HEAD"], text=True).strip()
    if actual != REVISION or subprocess.check_output(["git", "-C", str(source), "status", "--porcelain"], text=True).strip():
        raise SystemExit("BVC2 source must be the pinned, unmodified revision")
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
    ndk = options.ndk or sdk / "ndk" / NDK_VERSION
    ndk = ndk.resolve()
    properties = dict(line.split("=", 1) for line in (ndk / "source.properties").read_text().splitlines() if "=" in line)
    revision = next((value.strip() for key, value in properties.items() if key.strip() == "Pkg.Revision"), "")
    if revision != NDK_VERSION:
        raise SystemExit(f"Expected NDK {NDK_VERSION}, found {revision}")
    host = "darwin-x86_64" if platform.system() == "Darwin" else "linux-x86_64"
    tool = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    work = base / "arm64-v8a"
    work.mkdir(exist_ok=True)
    flags = ["--target-os=android", "--arch=aarch64", "--enable-cross-compile",
             f"--cc={tool / 'aarch64-linux-android24-clang'}", f"--ar={tool / 'llvm-ar'}",
             f"--ranlib={tool / 'llvm-ranlib'}", f"--strip={tool / 'llvm-strip'}",
             "--disable-autodetect", "--disable-doc", "--disable-debug", "--disable-everything",
             "--disable-programs", "--disable-network", "--disable-avdevice", "--disable-avformat",
             "--enable-avfilter", "--enable-swscale", "--enable-pic",
             "--enable-static", "--disable-shared", "--enable-decoder=bvc2,vvc",
             "--enable-gpl", "--enable-version3", "--disable-agpl", "--disable-avfilter-thread-frame"]
    with (base / "build.log").open("w") as log:
        run([source / "configure", *flags], work, log)
        run(["make", "-j8", "libavcodec/libavcodec.a", "libavutil/libavutil.a", "libswscale/libswscale.a"], work, log)
        config = (work / "config.h").read_text()
        for name in ("CONFIG_AGPL", "CONFIG_AVFILTER_THREAD_FRAME"):
            if f"#define {name} 0" not in config:
                raise SystemExit(f"Unexpected enabled component: {name}")
        target = ROOT / "libs/bvc2/arm64-v8a/libhongguo_bvc2.so"
        target.parent.mkdir(parents=True, exist_ok=True)
        run([tool / "aarch64-linux-android24-clang++", "-shared", "-fPIC", "-O2", "-std=c++17",
             "-fvisibility=hidden", "-static-libstdc++", f"-I{source}", f"-I{work}",
             ROOT / "app/src/main/cpp/bvc2_jni.cpp",
             "-Wl,--start-group", work / "libavcodec/libavcodec.a", work / "libavutil/libavutil.a",
             work / "libswscale/libswscale.a", "-Wl,--end-group", "-landroid", "-llog", "-lm", "-ldl", "-lz", "-lEGL", "-lGLESv2",
             "-Wl,--exclude-libs,ALL", "-Wl,-z,defs", "-Wl,-z,max-page-size=16384",
             f"-Wl,--version-script={ROOT / 'app/src/main/cpp/bvc2.exports'}", "-o", target], work, log)
        run([tool / "llvm-strip", "--strip-unneeded", target], work, log)
    # long: JNI仅导出自身入口，不依赖 FFmpegKit 中同名的 avcodec/avutil 动态库。
    symbols = subprocess.check_output([str(tool / "llvm-nm"), "-D", "--defined-only", str(target)], text=True)
    if any(not line.split()[-1].startswith(("JNI_OnLoad", "Java_com_duanju_player_playback_Bvc2Native_"))
           for line in symbols.splitlines() if line.strip()):
        raise SystemExit("Unexpected public native symbols")
    needed = subprocess.check_output([str(tool / "llvm-readelf"), "-d", str(target)], text=True)
    if "libavcodec.so" in needed or "libavutil.so" in needed or "libc++_shared.so" in needed:
        raise SystemExit("Unexpected shared codec dependency")
    manifest = {"source": "https://github.com/librempeg/librempeg.git", "revision": REVISION,
                "ndk": NDK_VERSION, "abi": "arm64-v8a", "api": 24, "configure": flags,
                "sha256": hashlib.sha256(target.read_bytes()).hexdigest(),
                "jniSha256": hashlib.sha256((ROOT / "app/src/main/cpp/bvc2_jni.cpp").read_bytes()).hexdigest(),
                "surfaceSha256": hashlib.sha256((ROOT / "app/src/main/cpp/bvc2_surface.h").read_bytes()).hexdigest()}
    # long: 可移植构建说明不能依赖当前机器的 SDK 绝对路径。
    manifest["configure"] = [flag.replace(str(tool), "$NDK_TOOLCHAIN/bin") for flag in flags]
    (ROOT / "libs/bvc2/build-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    for name in ("COPYING.GPLv3", "LICENSE.md"):
        shutil.copy2(source / name, ROOT / "licenses/librempeg" / name)
    print(f"Built {target.name}: {target.stat().st_size} bytes, sha256={manifest['sha256']}")


if __name__ == "__main__":
    main()
