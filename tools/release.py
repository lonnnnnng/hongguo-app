#!/usr/bin/env python3
"""long: 本地发布制品校验/打包；不创建标签、不上传、不操作设备。

交付物只含两个正式签名 APK、GPL 许可证文本和 SHA-256 清单；
源码不随 Release 打包（需要时按同一 tag 从私有仓库 `git archive` 取得），
避免每次发版多花几分钟生成 50 MB 归档。
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
CERT = "f50ca2d789c56948d2214114cd8761cd0c3a6c604fb719a45459ec53d92e2ac6"
REVISION = "e375cbb14fc3ba0ce86703465b441b891270d599"
TLS_SHA = "a7e8bcbec0e6f761b4af24f25677626b35f762f68eef79c08677a363212d11f6"
LIBRARY = "libs/bvc2/arm64-v8a/libhongguo_bvc2.so"
LIBRARIES = {"arm64-v8a": (LIBRARY, "build-manifest.json"),
             "armeabi-v7a": ("libs/bvc2/armeabi-v7a/libhongguo_bvc2.so", "build-manifest-armeabi-v7a.json")}
# long: 双包发布：手机用 arm64，32 位投影仪/电视盒子用 armeabi-v7a。
APK_NAMES = {"arm64-v8a": "arm64-v8a", "armeabi-v7a": "armeabi-v7a"}


def apk_paths(root):
    directory = root / "app/build/outputs/apk/release"
    return {abi: directory / f"app-{abi}-release.apk" for abi in LIBRARIES}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def run(args, cwd=ROOT, data=None):
    return subprocess.run([str(a) for a in args], cwd=cwd, input=data, check=True,
                          stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout


def git(*args, cwd=ROOT, data=None):
    return run(["git", "--no-replace-objects", "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false", *args], cwd, data)


def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def clean_commit(root=ROOT):
    require(not git("status", "--porcelain", "--untracked-files=all", cwd=root).strip(),
            "源码有未提交改动；提交后才能构建正式分发包")
    return git("rev-parse", "HEAD", cwd=root).decode().strip()


def version(root):
    source = (root / "app/build.gradle.kts").read_text()
    name = re.search(r'versionName\s*=\s*"([0-9.]+)"', source)
    code = re.search(r'versionCode\s*=\s*(\d+)', source)
    require(name and code, "版本声明缺失或不明确")
    return name[1], int(code[1])


def check_native(root):
    manifests = {abi: check_native_abi(root, abi, library, name) for abi, (library, name) in LIBRARIES.items()}
    return manifests["arm64-v8a"]


def check_native_abi(root, abi, library, name):
    manifest = json.loads((root / "libs/bvc2" / name).read_text())
    require((manifest["revision"], manifest["tlsVersion"], manifest["tlsArchiveSha256"],
             manifest["ndk"], manifest["abi"], manifest["api"], manifest["binary"]) ==
            (REVISION, "3.6.7", TLS_SHA, "28.2.13676358", abi, 24, library), "原生依赖固定版本不符")
    require("--disable-agpl" in manifest["configure"] and "--enable-agpl" not in manifest["configure"], "原生许可开关异常")
    patches = sorted((root / "tools/native/patches").glob("librempeg-*.patch"))
    files = [p for p in (root / "app/src/main/cpp").iterdir() if p.is_file()] + patches
    files += [root / "tools/native" / name for name in ("build_bvc2.py", "build_media_probe.py", "build_tls.py")]
    require({str(p.relative_to(root)): sha(p) for p in files} == manifest["sourceSha256"], "原生源码文件集合或摘要不符，请重建原生库")
    require(hashlib.sha256(b"".join(p.read_bytes() for p in patches)).hexdigest() == manifest["patchSha256"], "原生补丁摘要不符")
    require(sha(root / library) == manifest["sha256"], f"原生库摘要不符：{abi}")
    return manifest


def sdk_tool(name):
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk and (ROOT / "local.properties").is_file():
        match = re.search(r"^sdk.dir=(.+)$", (ROOT / "local.properties").read_text(), re.M)
        sdk = match[1] if match else None
    tool = Path(sdk or Path.home() / "Library/Android/sdk") / "build-tools/36.0.0" / name
    require(tool.is_file(), f"缺少 Android Build Tools 36.0.0：{name}")
    return tool


def apk_abi(apk):
    with zipfile.ZipFile(apk) as archive:
        abis = sorted({p.split("/")[1] for p in archive.namelist() if p.startswith("lib/") and p.endswith(".so")})
    require(len(abis) == 1 and abis[0] in LIBRARIES, f"APK 必须且只能包含一个已支持 ABI：{abis}")
    return abis[0]


def check_apk(apk, source, commit):
    abi = apk_abi(apk)
    output = run([sdk_tool("apksigner"), "verify", "--print-certs", apk]).decode()
    certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)", output)
    require(certs == [CERT], "APK 不是既有正式签名身份")
    badging = run([sdk_tool("aapt"), "dump", "badging", apk]).decode()
    name, code = version(source)
    require(f"package: name='com.duanju.player' versionCode='{code}' versionName='{name}'" in badging,
            "APK 包名或版本与源码不符")
    require(f"native-code: '{abi}'" in badging, f"APK 声明的原生架构与内容不符：{abi}")
    with zipfile.ZipFile(apk) as archive:
        entries = archive.namelist()
        require(len(entries) == len(set(entries)), "APK 存在重复条目")
        library = LIBRARIES[abi][0]
        require(sorted(p for p in entries if p.startswith("lib/") and p.endswith(".so")) ==
                [f"lib/{abi}/libhongguo_bvc2.so"], "APK 原生库集合不符")
        require("assets/native-api-profile.json" not in entries, "APK 不应携带旧共享设备身份")
        require(hashlib.sha256(archive.read(f"lib/{abi}/libhongguo_bvc2.so")).hexdigest() == sha(source / library),
                f"APK 与源码不匹配：{abi} 原生媒体库")
        revisions = re.findall(r'revision: "([0-9a-f]{40})"', archive.read("META-INF/version-control-info.textproto").decode())
        require(revisions == [commit], "APK 的 Git 提交已过期，请重新构建")


def apk_revision(apk):
    """long: 从 APK 的版本信息取它真正构建时的提交，不再依赖源码归档。"""
    with zipfile.ZipFile(apk) as archive:
        revisions = re.findall(r'revision: "([0-9a-f]{40})"',
                               archive.read("META-INF/version-control-info.textproto").decode())
    require(len(revisions) == 1, "APK 缺少唯一 Git 提交号")
    return revisions[0]


def require_known_commit(commit, root=ROOT):
    try:
        git("cat-file", "-e", commit + "^{commit}", cwd=root)
    except subprocess.CalledProcessError:
        raise ValueError(f"APK 记录的提交不在当前仓库：{commit}") from None
    # long: 允许发布后追加文档提交，但 APK 不能来自与 HEAD 无关的旁支提交。
    result = subprocess.run(
        ["git", "--no-replace-objects", "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false",
         "merge-base", "--is-ancestor", commit, "HEAD"],
        cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    require(result.returncode == 0, f"APK 的 Git 提交不属于当前分支历史：{commit}")


def check_tree(root, commit, repository):
    """long: 逐 blob 对照指定提交，避免正确版本号掩盖未提交源码或漏文件。"""
    expected = set()
    for record in git("ls-tree", "-r", "-z", commit, cwd=repository).split(b"\0"):
        if not record:
            continue
        meta, path = record.split(b"\t", 1)
        mode, kind, digest = meta.split()
        relative = path.decode()
        require(kind == b"blob" and mode in (b"100644", b"100755"), "源码提交含未支持的链接/子模块")
        file = root / relative
        require(file.is_file(), f"源码缺文件：{relative}")
        require(file.stat().st_mode & 0o111 == (0o111 if mode == b"100755" else 0),
                f"源码执行权限不符：{relative}")
        data = file.read_bytes()
        actual = hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()
        require(actual == digest.decode(), f"源码不属于指定提交：{relative}")
        expected.add(relative)
    return expected


def verify_assets(directory, root=ROOT):
    """long: 交付物只有两个 APK、GPL 文本和 SHA-256 清单；源码按同一 tag 从私有仓库取得。"""
    apks = {}
    for abi in LIBRARIES:
        matches = list(directory.glob(f"hongguo-app-v*-{APK_NAMES[abi]}.apk"))
        require(len(matches) == 1, f"必须有且只有一个 {abi} 正式 APK")
        apks[abi] = matches[0]
    stems = {apk.name.removesuffix(f"-{APK_NAMES[abi]}.apk") for abi, apk in apks.items()}
    require(len(stems) == 1, "两个 APK 的版本名不一致")
    stem = stems.pop()
    assets = {apk.name for apk in apks.values()} | {"GPL-3.0-only.txt"}
    require({p.name for p in directory.iterdir() if p.is_file()} == assets | {"SHA256SUMS"},
            "发布文件名单必须恰好包含两个 APK、GPL 文本和 SHA256SUMS")
    sums = {}
    for line in (directory / "SHA256SUMS").read_text().splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([^/\\]+)", line)
        require(match and match[2] not in sums, "SHA256SUMS 格式或重复项异常")
        sums[match[2]] = match[1]
    require(set(sums) == assets, "SHA256SUMS 文件名单不完整")
    for name, digest in sums.items():
        require(sha(directory / name) == digest, f"制品校验失败：{name}")
    require(sha(directory / "GPL-3.0-only.txt") == sha(root / "licenses/GPL-3.0-only.txt"),
            "许可证与源码不符")
    require(stem == "hongguo-app-v" + version(root)[0], "发布文件名与版本不符")
    commit = None
    for abi, apk in apks.items():
        require(apk_abi(apk) == abi, f"APK 架构与文件名不符：{apk.name}")
        # long: 提交号取自 APK 自身，因此发布后再补文档提交仍可重新校验。
        revision = apk_revision(apk)
        require_known_commit(revision, root)
        check_apk(apk, root, revision)
        commit = commit or revision
        require(commit == revision, "两个 APK 的 Git 提交不一致")
    return commit


def package(output, root=ROOT):
    commit = clean_commit(root)
    check_native(root)
    apks = apk_paths(root)
    for apk in apks.values():
        check_apk(apk, root, commit)
    license_text = root / "licenses/GPL-3.0-only.txt"
    require(license_text.is_file(), "缺少 GPL 许可证文本")
    require(not output.exists(), "输出目录已存在，请指定新目录")
    name, _ = version(root)
    stem = "hongguo-app-v" + name
    with tempfile.TemporaryDirectory(prefix="hongguo-package-") as temporary:
        prepared = Path(temporary) / "assets"
        prepared.mkdir()
        for abi, apk in apks.items():
            shutil.copyfile(apk, prepared / f"{stem}-{APK_NAMES[abi]}.apk")
        shutil.copyfile(license_text, prepared / "GPL-3.0-only.txt")
        (prepared / "SHA256SUMS").write_text("".join(f"{sha(p)}  {p.name}\n" for p in sorted(prepared.iterdir())))
        verify_assets(prepared, root)
        require(clean_commit(root) == commit, "打包期间源码发生变化")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(prepared, output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    check = sub.add_parser("check", help="检查当前原生库；可附加检查 APK")
    check.add_argument("--apk", type=Path)
    sub.add_parser("build", help="干净源码执行完整测试和正式构建")
    pack = sub.add_parser("package", help="从已提交源码及正式 APK 生成两个 APK 资产")
    pack.add_argument("--output", type=Path, required=True)
    verify = sub.add_parser("verify", help="重新校验发布资产和对应源码")
    verify.add_argument("--assets", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "check":
        check_native(ROOT)
        if args.apk:
            check_apk(args.apk.resolve(), ROOT, clean_commit())
    elif args.command == "build":
        commit = clean_commit()
        # long: AGP 的版本控制元数据必须随提交刷新，不能复用旧 APK 中的 revision。
        subprocess.run(["./gradlew", ":app:extractReleaseVersionControlInfo", "--rerun-tasks"], cwd=ROOT, check=True)
        subprocess.run(["./gradlew", ":app:testDebugUnitTest", ":app:lintDebug", ":app:lintRelease",
                        ":app:assembleDebug", ":app:assembleRelease"], cwd=ROOT, check=True)
        require(clean_commit() == commit, "构建期间源码发生变化")
        check_native(ROOT)
        for apk in apk_paths(ROOT).values():
            check_apk(apk, ROOT, commit)
    elif args.command == "package":
        package(args.output.resolve())
    else:
        verify_assets(args.assets.resolve())
    print("校验通过：" + args.command)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"发布检查失败：{error}") from error
