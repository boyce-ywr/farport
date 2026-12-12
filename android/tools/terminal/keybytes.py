#!/usr/bin/env python3
# 把到达 pty 的每个字节按十六进制打出来（原始模式，不回显、不解释）。按 q 退出。
# 在远端（或本地 shell）里跑它，再按终端键盘上的键，看到的就是 Farport 实际发出的字节。
#   python3 keybytes.py            # 行模式（shell 提示符下的语义）
#   python3 keybytes.py claude     # 先把窗口标题设成 claude、藏起光标：终端会把它认成 AI CLI
import os, sys, termios, tty
fd = 0
old = termios.tcgetattr(fd)
if len(sys.argv) > 1:   # hex.py claude：先把标题设成 claude、藏起光标（让终端认成 AI CLI）
    sys.stdout.write('\033]0;%s\007\033[?25l' % sys.argv[1]); sys.stdout.flush()
tty.setraw(fd)
try:
    while True:
        b = os.read(fd, 1)
        if not b or b == b'q': break
        os.write(1, ('%02X ' % b[0]).encode())
finally:
    termios.tcsetattr(fd, termios.TCSADRAIN, old)
    if len(sys.argv) > 1: sys.stdout.write('\033]0;\007\033[?25h')
    print()
