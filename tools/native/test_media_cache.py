#!/usr/bin/env python3
"""long: 验证磁盘分段复用、缺口完整性、后台让路和真实编码转封装，独立于 UI 验收。"""
import argparse
from collections import Counter
from contextlib import contextmanager
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import subprocess
import tempfile
import threading

ROOT = Path(__file__).resolve().parents[2]
BLOCK = 512 * 1024


@contextmanager
def server(data, block_first=False):
    requests, lock = [], threading.Lock()
    entered, release = threading.Event(), threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_): pass
        def do_GET(self):
            start, end = map(int, self.headers['Range'][6:].split('-'))
            end = min(end, len(data) - 1)
            with lock:
                requests.append((start, end))
                first = len(requests) == 1
            if first and block_first:
                entered.set()
                release.wait(10)
            try:
                self.send_response(206)
                self.send_header('Content-Range', f'bytes {start}-{end}/{len(data)}')
                self.send_header('Content-Length', str(end - start + 1))
                self.send_header('Connection', 'close')
                self.end_headers()
                self.wfile.write(data[start:end + 1])
            except (BrokenPipeError, ConnectionResetError): pass

    http = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=http.serve_forever, daemon=True)
    thread.start()
    try:
        yield f'http://127.0.0.1:{http.server_port}/video', requests, entered, release
    finally:
        release.set()
        http.shutdown()
        http.server_close()
        thread.join()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--probe', type=Path, required=True)
    parser.add_argument('--encrypted-dir', type=Path)
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    probe = str(args.probe.resolve())
    results = []

    def run(*command):
        result = subprocess.run([probe, *map(str, command)], capture_output=True, text=True, timeout=90)
        assert result.returncode == 0, result.stderr
        return result.stdout

    data = (bytes(range(251)) * ((4 * 1024 * 1024 + 123) // 251 + 1))[:4 * 1024 * 1024 + 123]
    with tempfile.TemporaryDirectory(prefix='hongguo-cache-') as folder:
        output = Path(folder) / 'output.mp4'
        for mode in ('cache-bytes', 'cache-concurrent', 'cache-budget', 'cache-disk', 'cache-cancel'):
            with server(data) as (url, requests, _, _):
                report = json.loads(run(mode, url, output))
                if mode in ('cache-bytes', 'cache-concurrent'):
                    assert report['bytes'] == len(data)
                    assert report['sha256'] == hashlib.sha256(data).hexdigest()
                    assert Counter(start for start, _ in requests) == Counter(range(0, len(data), BLOCK)), requests
                    assert sum(end - start + 1 for start, end in requests) == len(data)
                if mode == 'cache-cancel': assert requests == []
                assert not Path(str(output) + '.range.tmp').exists(), 'raw cache lifetime leaked'
                results.append({'test': mode, 'passed': True, 'requests': len(requests), **report})
        with server(data, block_first=True) as (url, requests, entered, release):
            process = subprocess.Popen([probe, 'cache-priority', url, str(output)], stdin=subprocess.PIPE,
                                       stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            try:
                assert entered.wait(5), 'background request did not start'
                stdout, stderr = process.communicate('foreground\n', timeout=5)
                assert process.returncode == 0, stderr
                results.append(dict(test='cache-priority', passed=True, **json.loads(stdout)))
            finally:
                release.set()
                if process.poll() is None: process.kill(); process.wait()
        if args.encrypted_dir:
            for episode in (47, 48, 49):
                encrypted = args.encrypted_dir / f'episode{episode}-encrypted.mp4'
                baseline = args.encrypted_dir / f'episode{episode}-kotlin-clear.mp4'
                spade = args.encrypted_dir / f'episode{episode}.spade.txt'
                with server(encrypted.read_bytes()) as (url, requests, _, _):
                    report = json.loads(run('cache-remux', url, output, spade))
                    assert Counter(start for start, _ in requests) == Counter(range(0, encrypted.stat().st_size, BLOCK)), requests
                # long: CDN 已停，仍须能读取成品；逐包载荷、时间戳与逐帧图像均对照既有 Kotlin 明文基线。
                def packets(path):
                    return [r for r in map(json.loads, run('dump', path).splitlines()) if 'packet' in r]
                assert packets(output) == packets(baseline), f'episode {episode}: packets differ'
                assert run('decode', output) == run('decode', baseline), f'episode {episode}: frames differ'
                results.append(dict(test=f'cache-cenc-{episode}', passed=True, requests=len(requests), **report))
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(results, indent=2) + '\n')
    print(json.dumps(results, indent=2))


if __name__ == '__main__':
    main()
