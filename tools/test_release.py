"""long: 校验发布工具会拒绝脏源码、错签名、旧提交、危险归档和不完整资产，不调用发布接口。"""
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import release


class ReleaseValidationTest(unittest.TestCase):
    def test_dirty_or_untracked_source_cannot_be_packaged(self):
        for output in (b" M app/file.kt\n", b"?? forgotten.kt\n"):
            with patch.object(release, "git", return_value=output):
                with self.assertRaisesRegex(ValueError, "未提交"):
                    release.clean_commit()

    def test_archive_rejects_traversal_links_and_private_files(self):
        for name in ("../secret", "/tmp/secret", "src/keystore.properties", "src/key.p12",
                     "src/.git/config", "src/local.properties", "src/.env.dev", "src/app/build/test"):
            with self.subTest(name=name), self.assertRaises(ValueError):
                release.safe_member(tarfile.TarInfo(name))
        member = tarfile.TarInfo("src/link")
        member.type = tarfile.SYMTYPE
        member.linkname = "../secret"
        with self.assertRaises(ValueError):
            release.safe_member(member)

    def test_duplicate_archive_member_is_rejected_before_extraction(self):
        data = io.BytesIO()
        with tarfile.open(fileobj=data, mode="w") as archive:
            for _ in range(2):
                archive.addfile(tarfile.TarInfo("src/file"))
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(ValueError, "重复路径"):
                release.unpack(data.getvalue(), Path(directory))
            self.assertEqual([], list(Path(directory).iterdir()))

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
            names = [f"hongguo-app-v1-{abi}.apk" for abi in release.LIBRARIES] + [
                "hongguo-app-v1-source.tar.gz", "GPL-3.0-only.txt"]
            for name in names:
                (root / name).write_bytes(b"fixture")
            lines = [f"{release.sha(root / n)}  {n}\n" for n in names]
            for content in ("".join(lines[:2]), "".join(lines + [lines[0]]), "".join(lines).replace(release.sha(root / names[0]), "0" * 64)):
                (root / "SHA256SUMS").write_text(content)
                with self.assertRaises(ValueError):
                    release.verify_assets(root)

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
