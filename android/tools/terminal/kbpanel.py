#!/usr/bin/env python3
"""驱动靶机（1080 × 2400 @ 420dpi、三键导航）上的终端键盘面板：按键位算坐标，不依赖 uiautomator。
键位与 core/keyboard 的 PanelGeometry 一致；面板不贴屏幕底时用 KB_TOP 指定面板上沿的 px。
用法: kbpanel.py <命令> …（设备用 WPUI_DEVICE 指定，符号行当前页用 KB_PAGE，Sym 层用 KB_SYM=1）
  tap <id>...        依次点按
  type <字符串>      逐字点按（小写字母、符号行第 1 页的符号、空格、点）
  down <id> / up     按住 / 抬起（配合截图）
  move <id> [dx dy]  按住时移到某键（加偏移，dp）
  hold <id> <ms>     按住一段时间
  swipe <id1> <id2> <ms>
  xy <id>            打印中心坐标
"""
import subprocess, sys, time, os
DEV = os.environ.get('WPUI_DEVICE', '127.0.0.1:5587')
S = 2.625; W = 1080 / S
TOP = float(os.environ.get('KB_TOP', 2400 - 126 - 316 * S))   # 面板上沿的 px
PAGE = int(os.environ.get('KB_PAGE', 0)); SYM = os.environ.get('KB_SYM') == '1'
STRIP = [list('~/|\\{}[]()<>$'), list('#&*!?-_=+:;\'"'), ['home', 'end', 'pgup', 'pgdn', 'ins', 'del', 'ctrl_r', 'copy']]
def layout():
    kw = (W - 8 - 36) / 10; out = {}
    ks = STRIP[PAGE]; sw = (W - 8 - 3 * (len(ks) - 1)) / len(ks)
    for i, k in enumerate(ks): out[k] = (4 + i * (sw + 3), 5, sw, 36)
    y = 49
    fn = ['esc', 'tab', 'ctrl', 'alt', 'left', 'up', 'down', 'right', 'paste', 'ime', 'hide']; fw = (W - 8 - 4 * (len(fn) - 1)) / len(fn)
    for i, k in enumerate(fn): out[k] = (4 + i * (fw + 4), y, fw, 40)
    rows = ['1234567890', '@#%^&*-+=', '`,;:\'"_'] if SYM else ['qwertyuiop', 'asdfghjkl', 'zxcvbnm']
    y = 95
    for i, k in enumerate(rows[0]): out.setdefault(k, (4 + i * (kw + 4), y, kw, 50))
    y = 150; x0 = 4 + (W - 8 - (9 * kw + 32)) / 2
    for i, k in enumerate(rows[1]): out.setdefault(k, (x0 + i * (kw + 4), y, kw, 50))
    y = 205; side = (W - 8 - (7 * kw + 24) - 8) / 2
    out['shift'] = (4, y, side, 50)
    for i, k in enumerate(rows[2]): out.setdefault(k, (4 + side + 4 + i * (kw + 4), y, kw, 50))
    out['backspace'] = (W - 4 - side, y, side, 50)
    y = 260; symw = 1.45 * kw + .45 * 4; nlw = 1.25 * kw + .25 * 4; ew = 1.9 * kw + .9 * 4
    out['sym'] = (4, y, symw, 50); out['newline'] = (4 + symw + 4, y, nlw, 50)
    sp = W - 8 - symw - nlw - kw - ew - 16
    out['space'] = (4 + symw + 4 + nlw + 4, y, sp, 50)
    out['.'] = (W - 4 - ew - 4 - kw, y, kw, 50); out['enter'] = (W - 4 - ew, y, ew, 50)
    out['dots'] = (W / 2 - 14, 41, 28, 8)
    return out
L = layout()
def xy(k, dx=0, dy=0):
    x, y, w, h = L[k]; return round((x + w / 2 + dx) * S), round(TOP + (y + h / 2 + dy) * S)
def adb(*a): subprocess.run(['adb', '-s', DEV, 'shell'] + list(a), check=False)
def main():
    a = sys.argv[1:]; c = a[0]
    if c == 'tap':
        for k in a[1:]:
            x, y = xy(k); adb('input', 'tap', str(x), str(y)); time.sleep(0.35)
    elif c == 'type':
        for ch in a[1]:
            k = 'space' if ch == ' ' else ch
            x, y = xy(k); adb('input', 'tap', str(x), str(y)); time.sleep(0.3)
    elif c == 'down': x, y = xy(a[1]); adb('input', 'motionevent', 'DOWN', str(x), str(y))
    elif c == 'move': x, y = xy(a[1], *(float(v) for v in a[2:4])); adb('input', 'motionevent', 'MOVE', str(x), str(y))
    elif c == 'up': x, y = xy(a[1] if len(a) > 1 else 'space', *(float(v) for v in a[2:4])); adb('input', 'motionevent', 'UP', str(x), str(y))
    elif c == 'hold': x, y = xy(a[1]); adb('input', 'swipe', str(x), str(y), str(x), str(y), a[2])
    elif c == 'swipe': x, y = xy(a[1]); x2, y2 = xy(a[2]); adb('input', 'swipe', str(x), str(y), str(x2), str(y2), a[3])
    elif c == 'xy': print(*xy(a[1]))
main()
