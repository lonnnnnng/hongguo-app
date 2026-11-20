"""long: 校验发布工具会拒绝脏源码、错签名、旧提交和不完整资产，不调用发布接口。"""
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import release


class ReleaseValidationTest(unittest.TestCase):
    def test_release_build_only_compiles_release_once(self):
        with patch.object(release, "clean_commit", return_value="a" * 40), \
                patch.object(release.subprocess, "run") as run:
            release.build()
        run.assert_called_once()
        command = run.call_args.args[0]
        self.assertIn(":app:assembleRelease", command)
        self.assertIn("--build-cache", command)
        self.assertIn(["-x", ":app:lintVitalRelease"], [command[i:i + 2] for i in range(len(command) - 1)])
        self.assertFalse(any("test" in arg.lower() or "debug" in arg.lower() for arg in command))

    def test_packaging_creates_four_assets_without_rechecking_apks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "licenses").mkdir()
            (root / "licenses/GPL-3.0-only.txt").write_text("license")
            for abi, apk in release.apk_paths(root).items():
                apk.parent.mkdir(parents=True, exist_ok=True)
                with zipfile.ZipFile(apk, "w") as archive:
                    archive.writestr(f"lib/{abi}/libhongguo_bvc2.so", b"fixture")
            assets = root / "assets"
            with patch.object(release, "clean_commit", return_value="a" * 40), \
                    patch.object(release, "version", return_value=("1.2.3", 4)), \
                    patch.object(release, "check_apk") as check:
                release.package(assets, root)
            self.assertEqual(2, check.call_count)
            self.assertEqual({"hongguo-app-v1.2.3-arm64-v8a.apk", "hongguo-app-v1.2.3-armeabi-v7a.apk",
                              "GPL-3.0-only.txt", "SHA256SUMS"}, {p.name for p in assets.iterdir()})
            for line in (assets / "SHA256SUMS").read_text().splitlines():
                digest, name = line.split("  ")
                self.assertEqual(digest, release.sha(assets / name))

    def test_dirty_or_untracked_source_cannot_be_packaged(self):
        for output in (b" M app/file.kt\n", b"?? forgotten.kt\n"):
            with patch.object(release, "git", return_value=output):
                with self.assertRaisesRegex(ValueError, "未提交"):
                    release.clean_commit()

    def test_native_manifest_matches_current_source_set(self):
        release.check_native(release.ROOT)

    def test_apk_rejects_wrong_certificate_stale_revision_and_bundled_identity(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, data in [("app/build.gradle.kts", b'versionName = "1.2.3"\nversionCode = 4'),
                                   *[(library, b"native") for library, _ in release.LIBRARIES.values()]]:
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(data)
            apk = root / "test.apk"
            commit = "a" * 40
            def write(abi="arm64-v8a", revision=commit, profile=None, abis=None):
                with zipfile.ZipFile(apk, "w") as archive:
                    for name in abis or [abi]:
                        archive.writestr(f"lib/{name}/libhongguo_bvc2.so", b"native")
                    if profile is not None:
                        archive.writestr("assets/native-api-profile.json", profile)
                    archive.writestr("META-INF/version-control-info.textproto", f'revision: "{revision}"')
            def responses(cert=release.CERT, abi="arm64-v8a"):
                return [f"Signer #1 certificate SHA-256 digest: {cert}".encode(),
                        f"package: name='com.duanju.player' versionCode='4' versionName='1.2.3' native-code: '{abi}'".encode()]
            for abi in release.LIBRARIES:
                with self.subTest(abi=abi):
                    write(abi)
                    with patch.object(release, "sdk_tool", return_value="fixture"), patch.object(release, "run", side_effect=responses(abi=abi)):
                        release.check_apk(apk, root, commit)
            # long: 双包发布后每个 APK 只能带一个 ABI，混装库会让发布校验失去意义。
            write(abis=list(release.LIBRARIES))
            with self.assertRaisesRegex(ValueError, "只能包含一个"):
                release.check_apk(apk, root, commit)
            for cert, revision, profile, message in [("b" * 64, commit, None, "正式签名"),
                     (release.CERT, "b" * 40, None, "已过期"), (release.CERT, commit, b"old identity", "共享设备身份")]:
                write(revision=revision, profile=profile)
                with patch.object(release, "sdk_tool", return_value="fixture"), patch.object(release, "run", side_effect=responses(cert)):
                    with self.assertRaisesRegex(ValueError, message):
                        release.check_apk(apk, root, commit)

    def test_asset_checksum_rejects_duplicate_missing_and_tampered_entries(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            # long: 交付物只有两个 APK 和 GPL 文本；源码包不再随 Release 发布。
            names = [f"hongguo-app-v1-{abi}.apk" for abi in release.LIBRARIES] + ["GPL-3.0-only.txt"]
            for name in names:
                (root / name).write_bytes(b"fixture")
            lines = [f"{release.sha(root / n)}  {n}\n" for n in names]
            for content in ("".join(lines[:2]), "".join(lines + [lines[0]]), "".join(lines).replace(release.sha(root / names[0]), "0" * 64)):
                (root / "SHA256SUMS").write_text(content)
                with patch.object(release, "clean_commit", return_value="a" * 40), \
                        patch.object(release, "version", return_value=("1", 4)), \
                        patch.object(release, "check_apk"):
                    # 清单异常必须在触碰 APK 前就拒绝。
                    with self.assertRaises(ValueError):
                        release.verify_assets(root)

    def test_extra_source_archive_in_assets_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            names = [f"hongguo-app-v1-{abi}.apk" for abi in release.LIBRARIES] + ["GPL-3.0-only.txt"]
            for name in names:
                (root / name).write_bytes(b"fixture")
            (root / "hongguo-app-v1-source.tar.gz").write_bytes(b"legacy")
            lines = [f"{release.sha(root / n)}  {n}\n" for n in names]
            (root / "SHA256SUMS").write_text("".join(lines))
            with patch.object(release, "clean_commit", return_value="a" * 40), \
                    patch.object(release, "version", return_value=("1", 4)), \
                    patch.object(release, "check_apk"):
                with self.assertRaisesRegex(ValueError, "发布文件名单"):
                    release.verify_assets(root)

    def test_apk_revision_must_be_unique_and_reachable_from_head(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release.git("init", "--template=", cwd=root)
            (root / "file").write_text("first")
            release.git("add", "file", cwd=root)
            release.git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
                        "commit", "-m", "base", cwd=root)
            base = release.clean_commit(root)
            (root / "file").write_text("second")
            release.git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid",
                        "commit", "-am", "docs", cwd=root)
            # long: 发布后追加文档提交不应让已发布的 APK 失效。
            release.require_known_commit(base, root)
            apk = root / "fixture.apk"

            def write(proto):
                with zipfile.ZipFile(apk, "w") as archive:
                    archive.writestr("META-INF/version-control-info.textproto", proto)

            write(f'revision: "{base}"')
            self.assertEqual(base, release.apk_revision(apk))
            write('revision: "' + base + '"\nrevision: "' + "b" * 40 + '"')
            with self.assertRaisesRegex(ValueError, "唯一 Git 提交号"):
                release.apk_revision(apk)
            with self.assertRaisesRegex(ValueError, "不在当前仓库"):
                release.require_known_commit("c" * 40, root)

    def test_source_blob_must_equal_committed_content(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release.git("init", "--template=", cwd=root)
            (root / "file.kt").write_text("committed")
            release.git("add", "file.kt", cwd=root)
            release.git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-m", "测试快照", cwd=root)
            commit = release.clean_commit(root)
            self.assertEqual({"file.kt"}, release.check_tree(root, commit, root))
            (root / "file.kt").write_text("changed")
            with self.assertRaisesRegex(ValueError, "不属于指定提交"):
                release.check_tree(root, commit, root)

    def test_source_execute_permission_must_survive_packaging(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release.git("init", "--template=", cwd=root)
            file = root / "gradlew"
            file.write_text("fixture")
            file.chmod(0o755)
            release.git("add", "gradlew", cwd=root)
            release.git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-m", "测试执行权限", cwd=root)
            commit = release.clean_commit(root)
            release.check_tree(root, commit, root)
            file.chmod(0o644)
            with self.assertRaisesRegex(ValueError, "执行权限"):
                release.check_tree(root, commit, root)

    def test_replacement_ref_cannot_change_meaning_of_pinned_commit(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release.git("init", "--template=", cwd=root)
            commits = []
            for content in ("pinned", "replaced"):
                (root / "file").write_text(content)
                release.git("add", "file", cwd=root)
                release.git("-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-m", content, cwd=root)
                commits.append(release.clean_commit(root))
            release.git("replace", commits[0], commits[1], cwd=root)
            with self.assertRaisesRegex(ValueError, "不属于指定提交"):
                release.check_tree(root, commits[0], root)


if __name__ == "__main__":
    unittest.main()
