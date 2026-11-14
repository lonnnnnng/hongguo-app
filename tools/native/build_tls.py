#!/usr/bin/env python3
"""long: 使用固定、校验过的 TLS 源码构建静态库，避免依赖开发机动态库。"""
import hashlib
from pathlib import Path
import subprocess
import shutil
import tarfile
import urllib.request

VERSION = "3.6.7"
SHA256 = "a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6"
URL = f"https://github.com/Mbed-TLS/mbedtls/releases/download/mbedtls-{VERSION}/mbedtls-{VERSION}.tar.bz2"


def build_tls(base: Path, toolchain=None, abi="arm64-v8a"):
    base.mkdir(parents=True, exist_ok=True)
    archive = base / f"mbedtls-{VERSION}.tar.bz2"
    bundled = Path(__file__).resolve().parents[2] / "vendor" / archive.name
    if not archive.exists() and bundled.is_file():
        shutil.copy2(bundled, archive)
    if not archive.exists():
        with urllib.request.urlopen(URL, timeout=60) as response:
            archive.write_bytes(response.read())
    if hashlib.sha256(archive.read_bytes()).hexdigest() != SHA256:
        raise RuntimeError("Mbed TLS source digest mismatch")
    source = base / f"mbedtls-{VERSION}"
    if not source.exists():
        with tarfile.open(archive) as content:
            content.extractall(base, filter="data")
    work = base / (f"android-{abi}" if toolchain else "host")
    install = work / "install"
    flags = ["cmake", "-S", str(source), "-B", str(work), "-DCMAKE_BUILD_TYPE=Release",
             "-DENABLE_PROGRAMS=OFF", "-DENABLE_TESTING=OFF", "-DUSE_SHARED_MBEDTLS_LIBRARY=OFF",
             "-DCMAKE_POSITION_INDEPENDENT_CODE=ON", f"-DCMAKE_INSTALL_PREFIX={install}"]
    if toolchain:
        flags += [f"-DCMAKE_TOOLCHAIN_FILE={toolchain}", f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-24"]
    with (base / (work.name + ".log")).open("w") as log:
        for command in (flags, ["cmake", "--build", str(work), "--parallel", "8"], ["cmake", "--install", str(work)]):
            subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True)
    return install
