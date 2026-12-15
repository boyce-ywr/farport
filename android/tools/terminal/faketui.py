#!/usr/bin/env python3
"""假的全屏程序：按指定的样子开备用屏 / 鼠标模式，把收到的每个事件记下来。滚动与鼠标手势在靶机上的确定性前台。

画面：标题一行、一个能滚的编号列表、底下一个输入框（样子照 herdr 里跑的 pi）、状态一行。
- 滚轮（SGR / urxvt / X10 三种写法都认）：列表滚 3 行，和 herdr / vim 一样。
- 左键按下 / 按住移动 / 抬起：按下那一行从按下的列到现在的列反色，状态行数「按下 / 移动 / 抬起」各几次、现在按没按着。
- 方向键：`--arrows history`（开了鼠标的模式默认如此）= 上键把上一条历史填进输入框、光标在行首，下键清空——
  herdr 把方向键原样转给窗格里的 pi 就是这个样子，滚动手势被错发成方向键时输入框一会儿有一会儿没有；
  `--arrows scroll`（没有鼠标的模式默认如此）= 列表滚 1 行，像 vim / less。
- Ctrl-C / Ctrl-D 退出（关掉开过的模式、回正常屏）。

`--modes` 决定开场发什么（名字与 feature/terminal 单测里的 TuiFixtures 一一对应，改一边要改另一边）：

  linux-herdr  ?1049h ?1000h ?1002h ?1003h ?1015h ?1006h   开发机上 herdr 0.9.5 实测
  conpty       ?1049h ?1003;1006h                          Windows ConPTY 替控制台程序要鼠标时发的那一条（未在真机抓过）
  only-1003    ?1049h ?1003h                               只透传了一部分
  only-1006    ?1049h ?1006h
  only-1000    ?1049h ?1000h
  urxvt        ?1049h ?1000h ?1015h
  no-mouse     ?1049h                                      vim / less / htop 的默认
  vim          ?1049h ?1h                                  另外开应用光标键（方向键是 ESC O A）
  main-mouse   ?1002h ?1006h                               不进备用屏、只开鼠标

`conpty` 模拟的是 Farport 这一侧看到的东西：真 Windows 上程序收到的不是这些字节（ConPTY 把它们翻成控制台输入记录），
但终端该发什么、收到什么，以这里为准。

用法: faketui.py --modes conpty [--arrows history|scroll] [--log 事件日志] [--lines 300]
日志每行：`秒 事件 参数 | 原始字节（十六进制）`。
"""
import argparse, fcntl, os, re, select, signal, struct, sys, termios, time, tty

E = '\x1b['
MODES = {
    'linux-herdr': ['?1049h', '?1000h', '?1002h', '?1003h', '?1015h', '?1006h'],
    'conpty': ['?1049h', '?1003;1006h'],
    'only-1003': ['?1049h', '?1003h'],
    'only-1006': ['?1049h', '?1006h'],
    'only-1000': ['?1049h', '?1000h'],
    'urxvt': ['?1049h', '?1000h', '?1015h'],
    'no-mouse': ['?1049h'],
    'vim': ['?1049h', '?1h'],
    'main-mouse': ['?1002h', '?1006h'],
}
LEAVE = ['?1006l', '?1015l', '?1003l', '?1002l', '?1000l', '?1l', '?25h', '?1049l']
HISTORY = '看一下这台电脑是否可以安装WSL2'

SGR = re.compile(rb'\x1b\[<(\d+);(\d+);(\d+)([Mm])')
URXVT = re.compile(rb'\x1b\[(\d+);(\d+);(\d+)M')
KEYS = {b'\x1b[A': 'up', b'\x1bOA': 'up', b'\x1b[B': 'down', b'\x1bOB': 'down', b'\x1b[5~': 'pgup', b'\x1b[6~': 'pgdn'}


def parse(buf):
    """从 buf 开头切一个事件：返回 (事件, 用掉的字节数)；不完整返回 (None, 0)。"""
    if buf[:1] != b'\x1b':
        return ('byte', buf[0]), 1
    if len(buf) < 3:
        return None, 0
    if buf[:3] == b'\x1b[M':
        if len(buf) < 6:
            return None, 0
        return ('mouse', 'x10', buf[3] - 32, buf[4] - 32, buf[5] - 32, True), 6
    m = SGR.match(buf)
    if m:
        return ('mouse', 'sgr', int(m[1]), int(m[2]), int(m[3]), m[4] == b'M'), m.end()
    m = URXVT.match(buf)
    if m:
        return ('mouse', 'urxvt', int(m[1]) - 32, int(m[2]), int(m[3]), True), m.end()
    for seq, name in KEYS.items():
        if buf.startswith(seq):
            return ('key', name), len(seq)
    if buf[1:2] in b'[O' and not re.match(rb'\x1b[\[O][0-9;<]*[A-Za-z~]', buf):
        return None, 0
    m = re.match(rb'\x1b[\[O][0-9;<]*[A-Za-z~]', buf)
    return ('other',), m.end() if m else 1


class Tui:
    def __init__(self, a):
        self.a = a
        self.top = None  # 第一次画的时候贴到底
        self.text = ''
        self.n = dict(wheel=0, key=0, press=0, move=0, release=0)
        self.held = None  # (col, row) 按下的位置
        self.at = None
        self.last = '-'
        self.t0 = time.time()
        self.log = open(a.log, 'w', buffering=1) if a.log else None

    def size(self):
        r, c, _, _ = struct.unpack('HHHH', fcntl.ioctl(1, termios.TIOCGWINSZ, b'\0' * 8))
        return max(r, 8), max(c, 20)

    def body(self):
        return self.size()[0] - 5

    def note(self, what, raw):
        self.last = what
        if self.log:
            self.log.write('%8.3f %-28s | %s\n' % (time.time() - self.t0, what, raw.hex(' ')))

    def scroll(self, lines):
        self.top = min(max((self.top or 0) - lines, 0), max(0, self.a.lines - self.body()))

    def on(self, ev, raw):
        if ev[0] == 'mouse':
            _, proto, b, c, r, down = ev
            if b in (64, 65):
                self.n['wheel'] += 1
                self.scroll(3 if b == 64 else -3)
                self.note('wheel-%s %s %d,%d' % ('up' if b == 64 else 'down', proto, c, r), raw)
            elif b & 32:
                self.n['move'] += 1
                self.at = (c, r)
                self.note('move %s %d,%d%s' % (proto, c, r, '' if self.held else ' (not held)'), raw)
            elif down and b != 3:
                self.n['press'] += 1
                self.note('press %s %d,%d%s' % (proto, c, r, ' (ALREADY HELD)' if self.held else ''), raw)
                self.held = self.at = (c, r)
            else:
                self.n['release'] += 1
                self.note('release %s %d,%d%s' % (proto, c, r, '' if self.held else ' (NOT HELD)'), raw)
                self.held = None
        elif ev[0] == 'key':
            self.n['key'] += 1
            k = ev[1]
            if k in ('pgup', 'pgdn'):
                self.scroll(self.body() if k == 'pgup' else -self.body())
            elif self.a.arrows == 'scroll':
                self.scroll(1 if k == 'up' else -1)
            else:
                self.text = HISTORY if k == 'up' else ''
            self.note('key-' + k, raw)
        elif ev[0] == 'byte':
            b = ev[1]
            if b in (3, 4):
                return False
            self.note('byte', raw)
            if b == 0x7f:
                self.text = self.text[:-1]
            elif b == 0x0d:
                self.text = ''
            elif 0x20 <= b < 0x7f:
                self.text += chr(b)
        else:
            self.note('other', raw)
        return True

    def draw(self):
        rows, cols = self.size()
        if self.top is None:
            self.top = max(0, self.a.lines - self.body())
        out = [E + '?25l', E + 'H']
        title = ' faketui · %s · arrows=%s ' % (self.a.modes, self.a.arrows)
        out.append(E + '7m' + title[:cols].ljust(cols) + E + '0m')
        for i in range(self.body()):
            n = self.top + i + 1
            line = ('%4d  %s' % (n, 'the quick brown fox jumps over the lazy dog'))[:cols] if n <= self.a.lines else '~'
            y = i + 2
            out.append('%s%d;1H%sK' % (E, y, E))
            if self.held and self.held[1] == y and self.at:
                lo, hi = sorted((self.held[0], self.at[0]))
                line = line.ljust(cols)
                out.append(line[:lo - 1] + E + '7m' + line[lo - 1:hi] + E + '0m' + line[hi:])
            else:
                out.append(line)
        out.append('%s%d;1H%s' % (E, rows - 3, '─' * cols))
        out.append('%s%d;1H%sK%s' % (E, rows - 2, E, self.text))
        out.append('%s%d;1H%s' % (E, rows - 1, '─' * cols))
        n = self.n
        status = 'top=%d whl=%d key=%d dn=%d mv=%d up=%d %s' % (
            self.top + 1, n['wheel'], n['key'], n['press'], n['move'], n['release'], 'HELD' if self.held else 'idle')
        out.append('%s%d;1H%sK%s' % (E, rows, E, status[:cols - 1]))
        # 光标：有历史文字时在行首（pi 翻历史就是这样），否则在输入框开头
        out.append('%s%d;1H%s?25h' % (E, rows - 2, E))
        os.write(1, ''.join(out).encode())


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--modes', choices=sorted(MODES), required=True)
    p.add_argument('--arrows', choices=['history', 'scroll'])
    p.add_argument('--log')
    p.add_argument('--lines', type=int, default=300)
    a = p.parse_args()
    if not a.arrows:
        a.arrows = 'scroll' if a.modes in ('no-mouse', 'vim') else 'history'
    t = Tui(a)
    old = termios.tcgetattr(0)
    tty.setraw(0)
    os.write(1, ''.join(E + m for m in MODES[a.modes]).encode() + (E + '2J').encode())
    signal.signal(signal.SIGWINCH, lambda *_: t.draw())
    buf = b''
    try:
        t.draw()
        run = True
        while run:
            r, _, _ = select.select([0], [], [], 0.2)
            if not r:
                # 孤零零的一个 ESC 等不到后续：当普通字节
                if buf:
                    buf = buf[1:]
                continue
            d = os.read(0, 4096)
            if not d:
                break
            buf += d
            while buf and run:
                ev, used = parse(buf)
                if ev is None:
                    break
                run = t.on(ev, buf[:used])
                buf = buf[used:]
            t.draw()
    finally:
        os.write(1, ''.join(E + m for m in LEAVE).encode())
        termios.tcsetattr(0, termios.TCSADRAIN, old)


if __name__ == '__main__':
    main()
