#!/usr/bin/env python3
"""驱动 redroid 上的 Waypoint 做联调：按界面文字点按、截图、等待文字出现。
用法：wpui.py tap <文字> [exact] | tapnth <文字> <第几个，-1=最后一个> | tapscroll <文字> | long <文字>
      | wait <文字> [秒] | has <文字> | shot <名字> | texts
环境变量：WPUI_DEVICE（默认 127.0.0.1:5570）、WPUI_SHOTS（截图目录，默认 /tmp/wp-m2-shots）
"""
import os, re, subprocess, sys, time, html
DEV = ['adb', '-s', os.environ.get('WPUI_DEVICE', '127.0.0.1:5570')]
SHOTS = os.environ.get('WPUI_SHOTS', '/tmp/wp-m2-shots')

def sh(*a, text=True):
    return subprocess.run(DEV + list(a), capture_output=True, text=text).stdout

def dump():
    for _ in range(3):
        sh('shell', 'uiautomator', 'dump', '/sdcard/wp-ui.xml')
        x = sh('shell', 'cat', '/sdcard/wp-ui.xml')
        if '<node' in x: return x
        time.sleep(0.3)
    return ''

def nodes(x=None):
    x = x or dump()
    out = []
    for m in re.finditer(r'<node [^>]*?>', x):
        n = m.group(0)
        t = re.search(r' text="([^"]*)"', n); d = re.search(r' content-desc="([^"]*)"', n)
        b = re.search(r' bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        if not b: continue
        text = html.unescape(t.group(1) if t and t.group(1) else (d.group(1) if d else ''))
        if text: out.append((text, tuple(map(int, b.groups()))))
    return out

def find(text, exact=False):
    ns = nodes()
    for t, b in ns:
        if t == text: return b
    if not exact:
        for t, b in ns:
            if text in t: return b
    return None

def center(b): return ((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)

def tap(text, exact=False):
    b = find(text, exact)
    if not b: print('NOT FOUND:', text); return False
    x, y = center(b); sh('shell', 'input', 'tap', str(x), str(y)); return True

def long(text):
    b = find(text)
    if not b: print('NOT FOUND:', text); return False
    x, y = center(b); sh('shell', 'input', 'swipe', str(x), str(y), str(x), str(y), '700'); return True

def tapnth(text, n):
    """点第 n 个（从 1 起）文字完全等于 text 的节点。"""
    hits = [b for t, b in nodes() if t == text]
    if n < 0: n = len(hits) + 1 + n   # -1 = 最后一个
    if n < 1 or len(hits) < n: print('NOT FOUND:', text, n); return False
    x, y = center(hits[n - 1]); sh('shell', 'input', 'tap', str(x), str(y)); return True

def tapscroll(text, tries=8):
    """找不到就往下滑一屏再找。"""
    for _ in range(tries):
        if find(text): return tap(text)
        sh('shell', 'input', 'swipe', '540', '1700', '540', '900', '250'); time.sleep(0.7)
    print('NOT FOUND after scrolling:', text); return False

def wait(text, secs=10):
    end = time.time() + secs
    while time.time() < end:
        if find(text): return True
        time.sleep(0.3)
    print('TIMEOUT waiting for:', text); return False

def shot(name):
    p = f'{SHOTS}/{name}.png'
    with open(p, 'wb') as f: f.write(subprocess.run(DEV + ['exec-out', 'screencap', '-p'], capture_output=True).stdout)
    print(p)

if __name__ == '__main__':
    cmd, args = sys.argv[1], sys.argv[2:]
    if cmd == 'tap': sys.exit(0 if tap(args[0], exact=len(args) > 1 and args[1] == 'exact') else 1)
    elif cmd == 'tapscroll': sys.exit(0 if tapscroll(args[0]) else 1)
    elif cmd == 'tapnth': sys.exit(0 if tapnth(args[0], int(args[1])) else 1)
    elif cmd == 'long': sys.exit(0 if long(args[0]) else 1)
    elif cmd == 'wait': sys.exit(0 if wait(args[0], float(args[1]) if len(args) > 1 else 10) else 1)
    elif cmd == 'has': sys.exit(0 if find(args[0]) else 1)
    elif cmd == 'shot': shot(args[0])
    elif cmd == 'texts': print(' | '.join(t for t, _ in nodes()))
