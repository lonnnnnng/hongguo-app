#!/usr/bin/env python3
"""long: 本地发布制品校验/打包；不创建标签、不上传、不操作设备。"""
import argparse
import configparser
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
CERT = "660d706e5c983117554f75a3a540cab5abb905c5f740876314575c754a6a28f6"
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


def safe_member(member):
    path = PurePosixPath(member.name)
    require(not path.is_absolute() and ".." not in path.parts and "\\" not in member.name,
            "源码归档含不安全路径")
    require(member.isfile() or member.isdir(), "源码归档不能含链接或设备文件")
    require(not any(p in {"keystore", "keystore.properties", "local.properties", ".env", ".gradle", "build"}
                    or p.startswith(".env.") for p in path.parts), "源码归档含本机配置/构建目录")
    require(path.suffix.lower() not in {".jks", ".keystore", ".p12", ".pfx", ".pem", ".key"}, "源码归档含签名材料")
    if ".git" in path.parts:
        i = path.parts.index(".git")
        require(path.parts[max(0, i - 2):i] == ("vendor", "librempeg"), "仅 librempeg 可带独立 Git 对象")


def unpack(data, target, expected_root=None):
    with tarfile.open(fileobj=io.BytesIO(data)) as archive:
        members = archive.getmembers()
        names = [m.name.rstrip("/") for m in members]
        require(len(names) == len(set(names)), "源码归档含重复路径")
        for member in members:
            safe_member(member)
            if expected_root:
                require(PurePosixPath(member.name).parts[0] == expected_root, "源码归档根目录不符")
        archive.extractall(target, members=members, filter="data")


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


def check_embedded_git(source):
    # long: 解包后的 Git 只允许普通本地库配置，不执行归档中携带的 helper/filter/外部对象指向。
    config = configparser.ConfigParser()
    config.read(source / ".git/config")
    for section in config.sections():
        allowed = ({"repositoryformatversion", "filemode", "bare", "logallrefupdates", "ignorecase", "precomposeunicode"}
                   if section == "core" else {"url", "fetch"} if section == 'remote "origin"'
                   else {"remote", "merge"} if section.startswith('branch "') else set())
        require(set(config[section]) <= allowed, "内嵌 Git 配置含外部执行项")
    require(not any((source / ".git" / p).exists() for p in
                    ("commondir", "gitdir", "objects/info/alternates", "info/grafts")), "内嵌 Git 不是独立源码库")
    require(git("rev-parse", "HEAD", cwd=source).decode().strip() == REVISION, "librempeg 提交不符")
    git("fsck", "--connectivity-only", cwd=source)
    expected = check_tree(source, REVISION, source)
    actual = {str(p.relative_to(source)) for p in source.rglob("*") if p.is_file() and ".git" not in p.relative_to(source).parts}
    require(actual == expected, "librempeg 源码有额外文件")


def verify_assets(directory):
    apks = {}
    for abi in LIBRARIES:
        matches = list(directory.glob(f"hongguo-app-v*-{APK_NAMES[abi]}.apk"))
        require(len(matches) == 1, f"必须有且只有一个 {abi} 正式 APK")
        apks[abi] = matches[0]
    stems = {apk.name.removesuffix(f"-{APK_NAMES[abi]}.apk") for abi, apk in apks.items()}
    require(len(stems) == 1, "两个 APK 的版本名不一致")
    stem = stems.pop()
    assets = {apk.name for apk in apks.values()} | {stem + "-source.tar.gz", "GPL-3.0-only.txt"}
    require({p.name for p in directory.iterdir() if p.is_file()} == assets | {"SHA256SUMS"}, "发布文件名单必须恰好包含五项")
    sums = {}
    for line in (directory / "SHA256SUMS").read_text().splitlines():
        match = re.fullmatch(r"([0-9a-f]{64})  ([^/\\]+)", line)
        require(match and match[2] not in sums, "SHA256SUMS 格式或重复项异常")
        sums[match[2]] = match[1]
    require(set(sums) == assets, "SHA256SUMS 文件名单不完整")
    for name, digest in sums.items():
        require(sha(directory / name) == digest, f"制品校验失败：{name}")
    with tempfile.TemporaryDirectory(prefix="hongguo-verify-") as temporary:
        stage = Path(temporary)
        unpack((directory / (stem + "-source.tar.gz")).read_bytes(), stage, stem)
        source = stage / stem
        record = (source / "SOURCE_REVISION.txt").read_text()
        match = re.search(r"^hongguo-app ([0-9a-f]{40})$", record, re.M)
        require(match, "对应源码缺少完整提交号")
        commit = match[1]
        expected = check_tree(source, commit, ROOT)
        actual = {str(p.relative_to(source)) for p in source.rglob("*") if p.is_file()
                  and not str(p.relative_to(source)).startswith("vendor/")}
        require(actual == expected | {"SOURCE_REVISION.txt"}, "项目归档包含提交外文件")
        require({p.name for p in (source / "vendor").iterdir()} == {"librempeg", "mbedtls-3.6.7.tar.bz2"}, "vendor 文件集合不符")
        check_native(source)
        require(stem == "hongguo-app-v" + version(source)[0], "发布文件名与版本不符")
        require(sha(source / "vendor/mbedtls-3.6.7.tar.bz2") == TLS_SHA, "TLS 源码归档摘要不符")
        require(sha(directory / "GPL-3.0-only.txt") == sha(source / "licenses/GPL-3.0-only.txt"), "许可证与源码不符")
        check_embedded_git(source / "vendor/librempeg")
        for abi, apk in apks.items():
            require(apk_abi(apk) == abi, f"APK 架构与文件名不符：{apk.name}")
            check_apk(apk, source, commit)
    return commit


def stage_librempeg(source, target):
    require(clean_commit(source) == REVISION, "librempeg 不是固定的干净提交")
    # long: 仅封装当前提交与完整 tree 对象，生成独立浅库；不复制本机配置、hooks、reflog 或远端凭据。
    objects = git("rev-list", "--objects", "--no-object-names", REVISION + "^{tree}", cwd=source)
    pack = git("pack-objects", "--stdout", cwd=source, data=REVISION.encode() + b"\n" + objects)
    target.mkdir(parents=True)
    git("init", "--template=", cwd=target)
    git("index-pack", "--stdin", cwd=target, data=pack)
    (target / ".git/shallow").write_text(REVISION + "\n")
    (target / ".git/HEAD").write_text(REVISION + "\n")
    git("read-tree", REVISION, cwd=target)
    git("checkout-index", "--all", cwd=target)
    check_embedded_git(target)


def package(output, librempeg, tls):
    commit = clean_commit()
    manifest = check_native(ROOT)
    apks = apk_paths(ROOT)
    for apk in apks.values():
        check_apk(apk, ROOT, commit)
    require(sha(tls) == TLS_SHA, "Mbed TLS 源码归档摘要不符")
    require(not output.exists(), "输出目录已存在，请指定新目录")
    name, code = version(ROOT)
    stem = "hongguo-app-v" + name
    with tempfile.TemporaryDirectory(prefix="hongguo-package-") as temporary:
        stage = Path(temporary)
        source = stage / stem
        unpack(git("archive", "--format=tar", "--prefix=" + stem + "/", commit), stage, stem)
        stage_librempeg(librempeg, source / "vendor/librempeg")
        shutil.copyfile(tls, source / "vendor/mbedtls-3.6.7.tar.bz2")
        (source / "SOURCE_REVISION.txt").write_text(f"hongguo-app {commit}\nversion {name} / {code}\n"
            f"librempeg {REVISION}\nMbed TLS 3.6.7 SHA256 {TLS_SHA}\nnative library SHA256 {manifest['sha256']}\n")
        prepared = stage / "assets"
        prepared.mkdir()
        with tarfile.open(prepared / (stem + "-source.tar.gz"), "w:gz") as archive:
            archive.add(source, arcname=stem)
        for abi, apk in apks.items():
            shutil.copyfile(apk, prepared / f"{stem}-{APK_NAMES[abi]}.apk")
        shutil.copyfile(source / "licenses/GPL-3.0-only.txt", prepared / "GPL-3.0-only.txt")
        (prepared / "SHA256SUMS").write_text("".join(f"{sha(p)}  {p.name}\n" for p in sorted(prepared.iterdir())))
        verify_assets(prepared)
        require(clean_commit() == commit, "打包期间源码发生变化")
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copytree(prepared, output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    check = sub.add_parser("check", help="检查当前原生库；可附加检查 APK")
    check.add_argument("--apk", type=Path)
    sub.add_parser("build", help="干净源码执行完整测试和正式构建")
    pack = sub.add_parser("package", help="从已提交源码及正式 APK 生成四项资产")
    pack.add_argument("--librempeg-source", type=Path, required=True)
    pack.add_argument("--mbedtls-archive", type=Path, required=True)
    pack.add_argument("--output", type=Path, required=True)
    verify = sub.add_parser("verify", help="重新校验四项资产和对应源码")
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
        package(args.output.resolve(), args.librempeg_source.resolve(), args.mbedtls_archive.resolve())
    else:
        verify_assets(args.assets.resolve())
    print("校验通过：" + args.command)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, subprocess.CalledProcessError) as error:
        raise SystemExit(f"发布检查失败：{error}") from error
