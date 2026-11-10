#!/usr/bin/env python3
"""long: 本机 Range/TLS 故障服务器验证原生网络合同，不借真实 CDN 的偶然成功代替失败分支。"""
import argparse
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import ssl
import socket
import struct
import subprocess
import tempfile
import threading
import time

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def serve(data, fault="", tls=None):
    class Traffic(list):
        connections = 0
    ranges = Traffic()
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_GET(self):
            try:
                assert self.headers.get("Accept-Encoding") == "identity"
                assert self.headers.get("Referer") == "https://novel.snssdk.com/"
                requested = self.headers["Range"].removeprefix("bytes=").split("-")
                start, stop = int(requested[0]), int(requested[1])
                end = min(stop, len(data) - 1)
                ranges.append((start, end))
                request_index = len(ranges)
                if fault == "reset-once" and request_index == 1:
                    self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                    os.close(self.connection.detach())
                    return
                if fault.startswith("http-") or (fault == "503-twice" and request_index <= 2) or (fault == "503-later-once" and request_index == 2):
                    code = int(fault[5:]) if fault.startswith("http-") else 503
                    self.send_response(code)
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return
                if fault == "slow": time.sleep(2)
                self.send_response(200 if fault == "status" else 302 if fault == "redirect" else 206)
                if fault == "redirect": self.send_header("Location", "/target")
                total = len(data) + (1 if fault == "total-change" and len(ranges) > 1 else 0)
                self.send_header("Content-Range", f"bytes {start + (1 if fault == 'range' else 0)}-{end}/{total}")
                if fault == "duplicate": self.send_header("Content-Range", f"bytes {start}-{end}/{total}")
                size = end - start + 1
                self.send_header("Content-Length", str(size + (1 if fault == "length" else 0)))
                if fault == "encoding": self.send_header("Content-Encoding", "gzip")
                self.send_header("Connection", "close")
                self.end_headers()
                if fault == "reset-body-once" and request_index == 1:
                    self.wfile.write(data[start:start + size // 2])
                    self.wfile.flush()
                    self.connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                    os.close(self.connection.detach())
                    return
                if fault == "slow-body": time.sleep(2)
                if fault == "drip":
                    for byte in data[start:end + 1]:
                        self.wfile.write(bytes([byte]))
                        self.wfile.flush()
                        time.sleep(0.1)
                else:
                    self.wfile.write(data[start:end + 1 - (1 if fault == "truncated" else 0)])
                if fault == "overlong": self.wfile.write(b"EXTRA")
            except (BrokenPipeError, ConnectionResetError): pass
    context = None
    if tls:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(tls[0], tls[1])
    class Server(ThreadingHTTPServer):
        daemon_threads = True
        def get_request(self):
            connection, address = super().get_request()
            ranges.connections += 1
            if fault == "tls-reset-once" and ranges.connections == 1:
                connection.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                connection.close()
                raise ConnectionResetError("synthetic handshake reset")
            if context:
                try: connection = context.wrap_socket(connection, server_side=True)
                except Exception:
                    connection.close()
                    raise
            return connection, address
    server = Server(("127.0.0.1", 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"{'https' if tls else 'http'}://localhost:{server.server_port}/video", ranges
    finally:
        server.shutdown()
        server.server_close()
        thread.join()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--probe", type=Path, required=True)
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--deadline", action="store_true", help="Also exercise the real 30-second request deadline")
    options = parser.parse_args()
    options.report.parent.mkdir(parents=True, exist_ok=True)
    fixture = ROOT / "app/src/test/resources/media/hevc-cache-fixture.mp4"
    # long: 在 moov 前插入合法 free 盒，使解析必须跨多个 Range；样本位于它之前，stco 不变。
    original = fixture.read_bytes()
    at = 0
    while original[at + 4:at + 8] != b"moov": at += int.from_bytes(original[at:at + 4], "big")
    padding = (700_000).to_bytes(4, "big") + b"free" + bytes(700_000 - 8)
    media = original[:at] + padding + original[at:]
    results = []
    diagnostics = ""

    def run(url, mode="dump", ca=None, success=True, extra="-"):
        nonlocal diagnostics
        env = dict(os.environ)
        if ca: env["HONGGUO_MEDIA_CA_FILE"] = str(ca)
        else: env.pop("HONGGUO_MEDIA_CA_FILE", None)
        process = subprocess.run([str(options.probe.resolve()), mode, str(url), str(extra)], env=env,
                                 capture_output=True, text=True, timeout=35)
        diagnostics = process.stderr
        if success:
            assert process.returncode == 0, process.stderr
            return [json.loads(line) for line in process.stdout.splitlines()]
        assert process.returncode != 0, "损坏或未经验证的网络响应被接受"
        return process.stderr

    reference = run(fixture)
    with serve(media) as (url, ranges):
        assert run(url) == reference
        assert len(ranges) >= 2
        run(url, extra=500_000)
        results.append({"case": "http-range-tail-moov-and-seek", "passed": True, "requests": len(ranges)})
    for fault in ("status", "redirect", "range", "length", "encoding", "duplicate", "truncated", "total-change", "overlong"):
        with serve(media, fault) as (url, ranges):
            run(url, success=False)
            assert "retry=true" not in diagnostics, diagnostics
            assert "event=failure" in diagnostics, diagnostics
            if fault == "redirect": assert len(ranges) == 1
        results.append({"case": f"reject-{fault}", "passed": True})
    for fault, expected_retries in (("503-twice", 2), ("503-later-once", 1), ("reset-once", 1), ("reset-body-once", 1)):
        with serve(media, fault) as (url, ranges):
            assert run(url) == reference
            assert diagnostics.count("retry=true") == expected_retries, diagnostics
            assert "event=recovered" in diagnostics
            retried_offset = 1 if fault == "503-later-once" else 0
            assert ranges[retried_offset:retried_offset + expected_retries + 1] == [ranges[retried_offset]] * (expected_retries + 1), ranges
        results.append({"case": f"recover-{fault}", "passed": True, "retries": expected_retries})
    for status in (408, 500, 502, 503, 504, 403, 429):
        with serve(media, f"http-{status}") as (url, ranges):
            run(url, success=False)
            expected = 3 if status in (408, 500, 502, 503, 504) else 1
            assert len(ranges) == expected, ranges
            assert f"httpStatus={status}" in diagnostics and "nativeCode=" in diagnostics
            assert diagnostics.count("retry=true") == expected - 1
        results.append({"case": f"bounded-http-{status}", "passed": True, "requests": expected})
    # long: 后续 Range 失败经 C 回调返回后，Java/命令行仍需得到原始状态，不能退化为通用 I/O。
    with serve(media, "total-change") as (url, _):
        error = run(url, success=False)
        assert "视频分段范围或总长不匹配" in error and "stage=headers" in error
    with serve(media, "http-503") as (url, ranges):
        run(url, mode="cancel-backoff", success=False)
        assert len(ranges) == 1 and "event=retry_aborted" in diagnostics, diagnostics
    results.append({"case": "cancel-during-retry-backoff", "passed": True})
    for fault in ("slow", "slow-body"):
        with serve(media, fault) as (url, _):
            started = time.monotonic()
            run(url, mode="cancel-open", success=False)
            elapsed = time.monotonic() - started
            assert elapsed < 1.5, elapsed
            results.append({"case": f"cancel-inflight-{fault}", "passed": True, "seconds": round(elapsed, 3)})
    if options.deadline:
        with serve(media, "drip") as (url, _):
            started = time.monotonic()
            run(url, success=False)
            elapsed = time.monotonic() - started
            assert 29 <= elapsed < 33, elapsed
            results.append({"case": "30-second-total-deadline", "passed": True, "seconds": round(elapsed, 3)})
    with tempfile.TemporaryDirectory(prefix="tls-cases-", dir=options.report.parent) as tmp:
        work = Path(tmp)
        cert, key = work / "trusted.pem", work / "server.key"
        subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", str(key),
                        "-out", str(cert), "-days", "1", "-subj", "/CN=localhost", "-addext", "subjectAltName=DNS:localhost"],
                       check=True, capture_output=True)
        with serve(media, tls=(cert, key)) as (url, traffic):
            assert run(url, ca=cert) == reference
            before = traffic.connections
            run(url.replace("localhost", "127.0.0.1"), ca=cert, success=False)
            assert traffic.connections == before + 1 and "retry=true" not in diagnostics
            assert "tlsStage=tls_verify" in diagnostics and "verifyFlags=4 " in diagnostics, diagnostics
            before = traffic.connections
            run(url, success=False)
            assert traffic.connections == before
            other_cert, other_key = work / "other.pem", work / "other.key"
            subprocess.run(["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", str(other_key),
                            "-out", str(other_cert), "-days", "1", "-subj", "/CN=unrelated"], check=True, capture_output=True)
            run(url, ca=other_cert, success=False)
            assert "tlsStage=tls_verify" in diagnostics and "retry=true" not in diagnostics
            before = traffic.connections
            invalid_ca = work / "invalid.pem"
            invalid_ca.write_text("not a certificate")
            run(url, ca=invalid_ca, success=False)
            assert traffic.connections == before + 1 and "tlsStage=tls_ca_load" in diagnostics
            assert "retry=true" not in diagnostics
        for fault in ("tls-reset-once", "503-twice", "reset-body-once"):
            with serve(media, fault, tls=(cert, key)) as (url, _):
                assert run(url, ca=cert) == reference
                assert "retry=true" in diagnostics and "event=recovered" in diagnostics
            results.append({"case": f"https-recover-{fault}", "passed": True})
        for name in ("https-trusted", "reject-hostname", "reject-missing-ca", "reject-untrusted-ca"):
            results.append({"case": name, "passed": True})
    options.report.write_text(json.dumps({"cases": results}, indent=2) + "\n")
    print(json.dumps({"cases": results}, indent=2))


if __name__ == "__main__":
    main()
