#!/usr/bin/env python3
"""long: 比较独立工具生成的 CENC 文件和实际 BVC2 样本，避免仅用 mock 证明原生能力。"""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]


def spade_for(key):
    work = b"x" + key.hex().encode("ascii") + bytes(46)
    raw = bytearray(80)
    previous = [246, 85]
    for i, value in enumerate(work):
        old = previous[i & 1] ^ ((value + 21 + i.bit_count()) & 255)
        raw[i + 1] = old
        previous[i & 1] = old
    raw[0] = raw[1] ^ raw[2]
    return base64.b64encode(raw).decode("ascii")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--bvc2", type=Path, action="append", default=[])
    parser.add_argument("--encrypted-dir", type=Path)
    parser.add_argument("--report", type=Path, required=True)
    options = parser.parse_args()
    binary = options.probe.resolve()
    options.report.parent.mkdir(parents=True, exist_ok=True)
    results = []

    def probe(mode, path, extra="-", spade=None, success=True):
        args = [str(binary), mode, str(path), str(extra)]
        if spade: args.append(str(spade))
        process = subprocess.run(args, capture_output=True, text=True, timeout=180)
        if success and process.returncode:
            raise AssertionError(process.stderr)
        if not success:
            assert process.returncode != 0, "错误输入不应被当作成功"
            return process.stderr
        if mode == "key": return process.stdout.strip()
        return [json.loads(row) for row in process.stdout.splitlines()]

    def per_track(rows):
        return {index: [row for row in rows if row.get("packet") == index]
                for index in {row["packet"] for row in rows if "packet" in row}}

    with tempfile.TemporaryDirectory(prefix="cases-", dir=options.report.parent) as tmp:
        work = Path(tmp)
        key = bytes.fromhex("00112233445566778899aabbccddeeff")
        spade = work / "synthetic-spade.txt"
        spade.write_text(spade_for(key))
        assert probe("key", spade) == hashlib.sha256(key).hexdigest()
        invalid = work / "invalid-spade.txt"
        invalid.write_text("not-base64")
        probe("key", invalid, success=False)
        results.append({"case": "spade-key-vector-and-rejection", "passed": True})
        fixture = ROOT / "app/src/test/resources/media/hevc-cache-fixture.mp4"
        encrypted = work / "hevc-cenc.mp4"
        # long: CENC 由独立 FFmpeg 生成，原型必须还原每个 packet，而不是只验证 AES 算法调用。
        subprocess.run(["ffmpeg", "-v", "error", "-nostdin", "-i", str(fixture), "-c", "copy",
                        "-encryption_scheme", "cenc-aes-ctr", "-encryption_key", key.hex(),
                        "-encryption_kid", "0123456789abcdef0123456789abcdef", str(encrypted)], check=True)
        plain = probe("dump", fixture)
        clear = probe("dump", encrypted, spade=spade)
        assert per_track(clear) == per_track(plain)
        probe("dump", encrypted, success=False)
        probe("cancel", fixture, success=False)
        decrypted = work / "decrypted.mp4"
        probe("remux", encrypted, decrypted, spade)
        assert per_track(probe("dump", decrypted)) == per_track(plain)
        results.append({"case": "hevc-cenc-all-packets-and-clear-remux", "passed": True,
                        "packets": sum(map(len, per_track(clear).values()))})
        if options.encrypted_dir:
            # long: 显式启用真实资源对照，不让普通工程测试请求上游或依赖签名 URL。
            for episode in (47, 48, 49):
                folder = options.encrypted_dir
                encrypted = folder / f"episode{episode}-encrypted.mp4"
                reference = folder / f"episode{episode}-kotlin-clear.mp4"
                spade = folder / f"episode{episode}.spade.txt"
                expected = probe("dump", reference)
                actual = probe("dump", encrypted, spade=spade)
                assert expected == actual, f"episode {episode}: CENC 与 Kotlin 不一致"
                clear_file = work / f"episode{episode}-librempeg.mp4"
                probe("remux", encrypted, clear_file, spade)
                assert per_track(probe("dump", clear_file)) == per_track(expected)
                for target in (1_000_000, 17_300_000, 42_100_000, 3_700_000):
                    sought = probe("dump", encrypted, target, spade)
                    for index, rows in per_track(sought).items():
                        full = per_track(expected)[index]
                        assert rows == full[full.index(rows[0]):]
                        assert rows[0]["ptsUs"] <= target
                frames = probe("decode", reference)
                assert frames and probe("decode", clear_file) == frames
                results.append({"case": f"live-episode-{episode}-cenc-vs-kotlin", "passed": True,
                                "packets": sum(map(len, per_track(expected).values())), "frames": len(frames), "seekTargets": 4})
        for number, fixture in enumerate(options.bvc2):
            source = probe("dump", fixture)
            output = work / f"bvc2-{number}.mp4"
            probe("remux", fixture, output)
            remuxed = probe("dump", output)
            assert [row for row in source if "stream" in row] == [row for row in remuxed if "stream" in row]
            assert per_track(source) == per_track(remuxed)
            for target in (1_000_000, 17_300_000, 42_100_000, 3_700_000):
                sought = probe("dump", output, target)
                # long: 定位后样本必须来自完整时间轴的连续后缀，包含目标前关键帧且不丢后续包。
                for index, rows in per_track(sought).items():
                    full = per_track(source)[index]
                    at = full.index(rows[0])
                    assert rows == full[at:]
                    assert rows[0]["ptsUs"] <= target
            original_frames = probe("decode", fixture)
            output_frames = probe("decode", output)
            assert original_frames and original_frames == output_frames
            results.append({"case": fixture.name, "passed": True,
                            "packets": sum(map(len, per_track(source).values())),
                            "frames": len(original_frames), "seekTargets": 4,
                            "frameDigest": hashlib.sha256(json.dumps(output_frames).encode()).hexdigest()})
    options.report.write_text(json.dumps({"cases": results}, indent=2) + "\n")
    print(json.dumps({"cases": results}, indent=2))


if __name__ == "__main__":
    main()
