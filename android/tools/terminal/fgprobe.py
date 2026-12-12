#!/usr/bin/env python3
"""前台程序探针：在 pty 里按 Farport 终端的样子（TERM=xterm-256color、52 × 27）起一个程序，记下它的原始输出，
报告它打开了哪些「全屏程序迹象」（备用屏、鼠标跟踪、光标隐藏、键盘协议、OSC 标题、括号粘贴）。
Newline 键的前台识别（feature/terminal 的 Newline.kt）就是照这里量出来的结果写的，见 docs/terminal-keyboard.md。

用法: fgprobe.py <秒数> <原始输出.bin> [--keys '延迟秒:十六进制,延迟秒:十六进制'] -- 命令 参数...
例:   fgprobe.py 14 claude.bin -- claude
      fgprobe.py 20 codex.bin --keys '8:0d,15:03,15.6:03' -- codex     # 8 秒时回车，15 秒起连按 Ctrl-C 退出
注意: 只起程序、不提交任何 prompt；--keys 里不要单独发 0d 给一个写了内容的输入框。
"""
import os, pty, sys, time, select, re, fcntl, termios, struct, signal

def main():
    a = sys.argv[1:]
    secs = float(a[0]); out = a[1]; keys = []
    i = 2
    if a[i] == '--keys':
        for part in a[i + 1].split(','):
            d, h = part.split(':'); keys.append((float(d), bytes.fromhex(h)))
        i += 2
    assert a[i] == '--'
    cmd = a[i + 1:]
    env = dict(os.environ, TERM='xterm-256color', COLORTERM='truecolor', LANG='en_US.UTF-8')
    for k in list(env):
        if k.startswith(("TMUX", "CLAUDECODE", "CLAUDE_CODE_", "ANTHROPIC_")) and k not in ('ANTHROPIC_BASE_URL', 'ANTHROPIC_AUTH_TOKEN', 'ANTHROPIC_MODEL', 'CLAUDE_CODE_NO_FLICKER', 'CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC'):
            env.pop(k)
    pid, fd = pty.fork()
    if pid == 0:
        os.execvpe(cmd[0], cmd, env)
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack('HHHH', 27, 52, 0, 0))
    t0 = time.time(); buf = bytearray(); sent = 0; answered = 0
    while time.time() - t0 < secs:
        r, _, _ = select.select([fd], [], [], 0.05)
        if r:
            try: d = os.read(fd, 65536)
            except OSError: break
            if not d: break
            buf += d
            # answer what the Termux emulator answers: DA1 and cursor position
            n = buf.count(b'\x1b[c') + buf.count(b'\x1b[0c')
            while answered < n:
                os.write(fd, b'\x1b[?64;1;2;6;9;15;18;21;22c'); answered += 1
            if b'\x1b[6n' in d: os.write(fd, b'\x1b[1;1R')
        while sent < len(keys) and time.time() - t0 >= keys[sent][0]:
            os.write(fd, keys[sent][1]); sent += 1
    open(out, 'wb').write(buf)
    try: os.kill(pid, signal.SIGKILL)
    except OSError: pass
    report(bytes(buf))

def report(b):
    s = b.decode('utf-8', 'replace')
    on = {}
    for m in re.finditer(r'\x1b\[\?([0-9;]+)([hl])', s):
        for p in m.group(1).split(';'):
            on[p] = m.group(2)
    names = {'1': 'DECCKM app cursor keys', '25': 'cursor visible', '47': 'alt screen(47)', '1047': 'alt screen(1047)', '1049': 'alt screen(1049)',
             '1000': 'mouse press/release', '1002': 'mouse button-event', '1003': 'mouse any-event', '1006': 'mouse SGR', '1004': 'focus events',
             '2004': 'bracketed paste', '2026': 'synchronized output', '2031': 'theme notify'}
    print('DEC private modes (last value seen):')
    for p in sorted(on, key=int): print('  ?%s%s  %s' % (p, on[p], names.get(p, '')))
    print('kitty keyboard:', re.findall(r'\x1b\[([>=<?][0-9;]*)u', s) or 'none')
    print('modifyOtherKeys:', re.findall(r'\x1b\[>([0-9;]*)m', s) or 'none')
    print('OSC titles:', [(m.group(1), m.group(2)[:60]) for m in re.finditer(r'\x1b\]([012]);([^\x07\x1b]*)(?:\x07|\x1b\\)', s)][-6:] or 'none')
    print('other OSC:', sorted(set(re.findall(r'\x1b\]([0-9]+);', s)) - {'0', '1', '2'}) or 'none')
    print('queries:', sorted(set(re.findall(r'\x1b\[[>=?]?[0-9;]*[cnqu]|\x1b\[\?[0-9;]*\$p|\x1bP[^\x1b]*\x1b\\', s)))[:12])
    print('bytes:', len(b))

main()
