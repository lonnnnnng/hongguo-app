#!/usr/bin/env python3
"""long: 固定来源编译独立 BVC2 JNI；普通 Gradle 构建使用校验过的随仓库二进制。"""
import argparse
from pathlib import Path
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
    parser.add_argument("--abi", choices=("arm64-v8a", "armeabi-v7a"), default="arm64-v8a")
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
    # long: 生产库和离线原型共用固定来源、TLS 与补丁，避免验证一套源码却打包另一套。
    command = ["python3", str(ROOT / "tools/native/build_media_probe.py"), "--source", str(source), "--library", "--abi", options.abi]
    if options.ndk:
        command += ["--ndk", str(options.ndk)]
    subprocess.run(command, check=True)
    for name in ("COPYING.GPLv3", "LICENSE.md"):
        shutil.copy2(source / name, ROOT / "licenses/librempeg" / name)


if __name__ == "__main__":
    main()
