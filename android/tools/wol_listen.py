#!/usr/bin/env python3
# 真实验证用的 UDP 监听：收魔术包、逐字节比对、打日志。用法：wol-listen.py <端口> <MAC> <日志>
import socket, sys, time
port, mac, log = int(sys.argv[1]), bytes.fromhex(sys.argv[2].replace(':', '')), sys.argv[3]
expect = b'\xff' * 6 + mac * 16
s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(('0.0.0.0', port))
with open(log, 'a', buffering=1) as f:
    f.write(f'{time.strftime("%H:%M:%S")} listening 0.0.0.0:{port} expect {len(expect)} B for {sys.argv[2]}\n')
    while True:
        d, a = s.recvfrom(2048)
        ok = d == expect
        diff = next((i for i in range(min(len(d), len(expect))) if d[i] != expect[i]), None)
        f.write(f'{time.strftime("%H:%M:%S")} from {a[0]}:{a[1]} len={len(d)} match={ok} first_diff={diff} head={d[:12].hex()} tail={d[-6:].hex()}\n')
