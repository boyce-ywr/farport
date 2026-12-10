#!/usr/bin/env python3
"""回环端口探测器：模仿开发机上常驻服务的行为（对新出现的回环监听口连上去发一个 GET /），
但只探本工作区 Gradle 测试进程自己开的监听口，而且每个监听口一出现就探——把「偶尔撞上」放大成「每次都撞上」。
用来验收涉及端口 / 连接的测试，背景与规则见 docs/testing.md。

用法（在 android/ 下）：
    python3 tools/testing/loopback_prober.py . /tmp/probe.log & P=$!
    ./gradlew :core:base:testDebugUnitTest :core:ssh:testDebugUnitTest --rerun-tasks; kill $P
    grep -c ' probed ' /tmp/probe.log      # 探到了几个监听口；是 0 说明没生效

PROBE_DELAY_MS=<毫秒>：发现监听口后等一会儿再探（0 抢在测试自己的连接之前，几十毫秒则落在测试中途）。
只读 /proc，只连 127.0.0.1，SIGTERM 结束。"""
import os, socket, sys, threading, time

ROOT, LOG = os.path.realpath(sys.argv[1]), open(sys.argv[2], 'a', buffering=1)
DELAY = float(os.environ.get('PROBE_DELAY_MS', '0')) / 1000
seen = set()          # (pid, inode)
count = 0

def workers():
    out = []
    for pid in os.listdir('/proc'):
        if not pid.isdigit():
            continue
        try:
            if os.stat(f'/proc/{pid}').st_uid != os.getuid():
                continue
            cmd = open(f'/proc/{pid}/cmdline', 'rb').read()
            if b'Gradle Test Executor' not in cmd:
                continue
            if os.path.realpath(os.readlink(f'/proc/{pid}/cwd')).startswith(ROOT + os.sep):
                out.append(pid)
        except OSError:
            pass
    return out

def inodes(pid):
    s = set()
    try:
        for fd in os.listdir(f'/proc/{pid}/fd'):
            try:
                l = os.readlink(f'/proc/{pid}/fd/{fd}')
            except OSError:
                continue
            if l.startswith('socket:['):
                s.add(l[8:-1])
    except OSError:
        pass
    return s

LOOP4 = '0100007F'
LOOP6 = ('0000000000000000FFFF00000100007F', '00000000000000000000000000000000', '00000000000000000000000001000000')

def listeners():
    res = {}
    for f in ('/proc/net/tcp', '/proc/net/tcp6'):
        try:
            lines = open(f).read().splitlines()[1:]
        except OSError:
            continue
        for ln in lines:
            p = ln.split()
            if p[3] != '0A':
                continue
            addr, port = p[1].rsplit(':', 1)
            if addr == LOOP4 or addr in LOOP6 or addr == '00000000':
                res[p[9]] = int(port, 16)
    return res

def probe(port):
    global count
    if DELAY:
        time.sleep(DELAY)
    try:
        s = socket.create_connection(('127.0.0.1', port), timeout=1)
        s.sendall(f'GET / HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUser-Agent: Go-http-client/1.1\r\nAccept-Encoding: gzip\r\n\r\n'.encode())
        s.settimeout(0.3)
        try:
            s.recv(256)
        except OSError:
            pass
        s.close()
        count += 1
        LOG.write(f'{time.time():.3f} probed {port}\n')
    except OSError as e:
        LOG.write(f'{time.time():.3f} probe {port} failed {e}\n')

last_scan = 0
pids = []
while True:
    now = time.time()
    if now - last_scan > 0.05:
        pids = workers(); last_scan = now
    if not pids:
        time.sleep(0.01); continue
    ls = listeners()
    for pid in pids:
        mine = inodes(pid)
        for ino, port in ls.items():
            if ino in mine and (pid, ino) not in seen:
                seen.add((pid, ino))
                threading.Thread(target=probe, args=(port,), daemon=True).start()
    time.sleep(0.001)
