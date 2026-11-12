#!/usr/bin/env python3
"""long: 仅操作本轮获授权的 Redmi，保存 UI 与脱敏日志供播放验收。"""
import argparse
import json
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

ADB = "/Users/long/Library/Android/sdk/platform-tools/adb"
SERIAL = "wsvwypiz7xwslvl7"
ROOT = Path(__file__).resolve().parents[2]
OUTPUT = ROOT / "app/build/reports/guoapp-redmi"


def adb(*args):
    return subprocess.run([ADB, "-s", SERIAL, *args], check=True, capture_output=True, timeout=20).stdout


def snapshot(name):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    adb("shell", "uiautomator", "dump", "/sdcard/guoapp-ui.xml")
    raw = adb("exec-out", "cat", "/sdcard/guoapp-ui.xml")
    tree = ET.fromstring(raw)
    nodes = []
    for node in tree.iter("node"):
        if node.get("package") != "com.duanju.player":
            continue
        if node.get("text") or node.get("content-desc") or node.get("clickable") == "true":
            nodes.append({key: node.get(key, "") for key in ("resource-id", "class", "text", "content-desc", "bounds", "clickable", "selected")})
    (OUTPUT / f"{name}.xml").write_bytes(raw)
    (OUTPUT / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))
    print(json.dumps(nodes, ensure_ascii=False, indent=2))


def logs(name):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    pid = adb("shell", "pidof", "com.duanju.player").decode().strip().split()[0]
    raw = adb("logcat", "-d", f"--pid={pid}", "-s", "NewApiClient:I", "PlaybackTrace:D", "PlayerActivity:D", "PlaybackDiagnostics:D", "PlaybackRecovery:I", "PlaybackCache:I", "AndroidRuntime:E").decode(errors="replace")
    raw = re.sub(r"https?://\S+", "[url-redacted]", raw)
    (OUTPUT / f"{name}.log").write_text(raw)
    # long: 文件保留当前进程的全部筛选日志；终端仅展示关键事件，系统解码日志多时不会挤掉最初报错。
    events = [line for line in raw.splitlines() if re.search(
        r"result=|event=(select|seek|player_error|video_codec_error|decoder_retry|invalidated|resume|pause|release)\b"
        r"|ended episode=|firstFrame episode=|预取.*(?:失败|完成)|AndroidRuntime", line)]
    print(json.dumps({"pid": pid, "saved": str(OUTPUT / f"{name}.log"), "eventCount": len(events)}, ensure_ascii=False))
    print("\n".join(events[-80:]))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("snapshot", "screenshot", "tap", "swipe", "key", "text", "logs"))
    parser.add_argument("values", nargs="*")
    args = parser.parse_args()
    if args.action == "snapshot":
        snapshot(args.values[0])
    elif args.action == "screenshot":
        OUTPUT.mkdir(parents=True, exist_ok=True)
        (OUTPUT / f"{args.values[0]}.png").write_bytes(adb("exec-out", "screencap", "-p"))
    elif args.action == "logs":
        logs(args.values[0])
    else:
        operation = {"tap": "tap", "swipe": "swipe", "key": "keyevent", "text": "text"}[args.action]
        adb("shell", "input", operation, *args.values)


if __name__ == "__main__":
    main()
