#!/usr/bin/env python3
"""在终端和一个真程序之间垫一层 pty：把终端发给程序的每一段字节记下来（按下 / 移动 / 抬起 / 滚轮 / 方向键都认出来），
可选把程序的鼠标模式开关改写成 Windows ConPTY 的样子。远端跑，Farport 连上来之后在 shell 里起。

  ptytap.py --log herdr.log -- herdr --session demo
  ptytap.py --log herdr.log --conpty -- herdr --session demo

`--conpty`：程序发的 `?1000 / 1002 / 1005 / 1015 / 1016 / 1006` 开关一律吃掉，`?1003h` 换成 `?1003;1006h`、`?1003l` 换成
`?1003;1006l`——终端这一侧看到的就是 ConPTY 替控制台程序要鼠标时发的那一条（microsoft/terminal `src/host/inputBuffer.cpp`）。
程序本身还是 Linux 上的那一个：它认 SGR 鼠标事件，所以终端按 1006 发过来的东西它照常处理。

日志每行：`秒 事件 | 原始字节（十六进制）`；事件名与 faketui.py 的日志一样。
"""
import argparse, fcntl, os, pty, re, select, signal, struct, sys, termios, time, tty

SGR = re.compile(rb'\x1b\[<(\d+);(\d+);(\d+)([Mm])')
URXVT = re.compile(rb'\x1b\[(\d+);(\d+);(\d+)M')
CSI = re.compile(rb'\x1b[\[O][0-9;<?]*[A-Za-z~]')
KEYS = {b'\x1b[A': 'key-up', b'\x1b[B': 'key-down', b'\x1bOA': 'key-up(app)', b'\x1bOB': 'key-down(app)',
        b'\x1b[5~': 'key-pgup', b'\x1b[6~': 'key-pgdn'}
MOUSE_MODE = re.compile(rb'\x1b\[\?(1000|1002|1003|1005|1006|1015|1016)([hl])')


def name(b, c, r, down, proto):
    if b in (64, 65):
        return 'wheel-%s %s %d,%d' % ('up' if b == 64 else 'down', proto, c, r)
    if b & 32:
        return 'move %s %d,%d' % (proto, c, r)
    return '%s %s %d,%d' % ('press' if down and b != 3 else 'release', proto, c, r)


def events(buf):
    """把一段输入切成事件：(名字, 字节)。"""
    i = 0
    while i < len(buf):
        if buf[i:i + 3] == b'\x1b[M' and len(buf) >= i + 6:
            b, c, r = buf[i + 3] - 32, buf[i + 4] - 32, buf[i + 5] - 32
            yield name(b, c, r, True, 'x10'), buf[i:i + 6]
            i += 6
            continue
        m = SGR.match(buf, i)
        if m:
            yield name(int(m[1]), int(m[2]), int(m[3]), m[4] == b'M', 'sgr'), m.group()
            i = m.end()
            continue
        m = URXVT.match(buf, i)
        if m:
            yield name(int(m[1]) - 32, int(m[2]), int(m[3]), True, 'urxvt'), m.group()
            i = m.end()
            continue
        m = CSI.match(buf, i)
        if m:
            yield KEYS.get(m.group(), 'seq'), m.group()
            i = m.end()
            continue
        j = i + 1
        while j < len(buf) and buf[j] != 0x1b:
            j += 1
        yield 'bytes', buf[i:j]
        i = j


def conpty(data):
    def sub(m):
        if m[1] == b'1003':
            return b'\x1b[?1003;1006' + m[2]
        return b''
    return MOUSE_MODE.sub(sub, data)


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--log', required=True)
    p.add_argument('--conpty', action='store_true')
    p.add_argument('cmd', nargs=argparse.REMAINDER)
    a = p.parse_args()
    cmd = a.cmd[1:] if a.cmd[:1] == ['--'] else a.cmd
    log = open(a.log, 'w', buffering=1)
    t0 = time.time()
    pid, fd = pty.fork()
    if pid == 0:
        os.execvp(cmd[0], cmd)

    def resize(*_):
        fcntl.ioctl(fd, termios.TIOCSWINSZ, fcntl.ioctl(0, termios.TIOCGWINSZ, b'\0' * 8))
    resize()
    signal.signal(signal.SIGWINCH, resize)
    old = termios.tcgetattr(0)
    tty.setraw(0)
    held = b''
    try:
        while True:
            try:
                r, _, _ = select.select([0, fd], [], [])
            except InterruptedError:
                continue
            if 0 in r:
                d = os.read(0, 4096)
                if not d:
                    break
                for what, raw in events(d):
                    log.write('%8.3f %-24s | %s\n' % (time.time() - t0, what, raw.hex(' ')))
                os.write(fd, d)
            if fd in r:
                try:
                    d = os.read(fd, 65536)
                except OSError:
                    break
                if not d:
                    break
                if a.conpty:
                    d = held + d
                    # 序列可能被切在两次 read 中间：结尾那段没写完的 CSI 留到下一次
                    cut = d.rfind(b'\x1b')
                    if cut >= 0 and not CSI.match(d, cut) and len(d) - cut < 16:
                        held, d = d[cut:], d[:cut]
                    else:
                        held = b''
                    for m in MOUSE_MODE.finditer(d):
                        log.write('%8.3f %-24s | %s\n' % (time.time() - t0, 'program: ?%s%s' % (m[1].decode(), m[2].decode()), m.group().hex(' ')))
                    d = conpty(d)
                os.write(1, d)
    finally:
        termios.tcsetattr(0, termios.TCSADRAIN, old)
        if a.conpty:
            os.write(1, b'\x1b[?1003;1006l')


if __name__ == '__main__':
    main()
