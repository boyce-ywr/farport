#!/usr/bin/env python3
"""VNC 双指滚动基准的数据处理（scroll-bench.sh 调它；单独也能用）。

  scroll_trace.py trace <logcat> [--sf <sf.txt>] [--mt <mtswipe 输出>] [--json out.json]
      解析 scroll-trace.patch 打出的 `FPTRACE` 日志（adb logcat -s System.out）
  scroll_trace.py shift <前.png> <后.png> [--box x0,y0,x1,y1]
      两张截图之间画面内容上下移了多少像素（正 = 内容下移）
  scroll_trace.py compare <a.json> <b.json> [...] [--labels 甲,乙,...] [--probe probe.txt] > summary.md
      出对比表（每个 json 一列）

时间轴（纳秒，CLOCK_MONOTONIC，与设备上 System.nanoTime、SurfaceFlinger、mtswipe 同一个钟；MotionEvent 只有毫秒精度）：
  gstart   手势判定为滚动的那个 MotionEvent（手指开始滑）
  wheel    某个 MotionEvent 换算出 n 格滚轮（ev = 事件产生，now = 调发送的时刻）
  sent     RFB PointerEvent 写进 socket 并 flush
  fbu      收到一次大面积（≥ 10% 屏）的 FramebufferUpdate（recv = 消息头到达，dec = 读完解码完；wait = 其间等网络的时间）
  upd/draw 该更新拷进位图（seq），画布 onDraw 画出
  present  SurfaceFlinger 真正上屏（dumpsys SurfaceFlinger --latency 的 actualPresent）
每次滑动取第一批滚轮：
  A = 事件→PointerEvent 上线，B = 上线→收到 FBU 消息头（远端出帧 + 链路），C = 收到→画出（收数据 + 解码 + 等 vsync），
  D = 画出→上屏，total = 事件→上屏，felt = 手指起滑→画面第一次动（上屏）。
"""
import json, re, sys


def pct(xs, p):
    if not xs:
        return None
    xs = sorted(xs)
    k = (len(xs) - 1) * p
    lo = int(k)
    hi = min(lo + 1, len(xs) - 1)
    return xs[lo] + (xs[hi] - xs[lo]) * (k - lo)


def summ(xs):
    return {'n': len(xs), 'p50': pct(xs, .5), 'p90': pct(xs, .9)}


def parse(lines):
    out = []
    for ln in lines:
        m = re.search(r'FPTRACE (\w+) (.*)', ln)
        if m:
            out.append((m.group(1), dict(re.findall(r'(\w+)=([-\w.,]+)', m.group(2)))))
    return out


def read_sf(path):
    pres = set()
    for ln in open(path, errors='replace'):
        f = ln.split()
        if len(f) == 3 and all(x.isdigit() for x in f):
            a = int(f[1])
            if 0 < a < (1 << 62):
                pres.add(a)
    return sorted(pres)


def read_mt(path):
    """mtswipe 的输出：每次滑动的起点（微秒）。"""
    return [int(m.group(1)) * 1000 for m in re.finditer(r'start_us (\d+)', open(path).read())]


def trace(path, sf=None, mt=None, mt_dur_ms=250):
    ev = parse(open(path, errors='replace'))
    present = read_sf(sf) if sf else []
    starts = read_mt(mt) if mt else []
    swipes, cur = [], None
    sents, fbus, upds, draws, ptrs, pdraws = [], [], [], [], [], []
    for kind, kv in ev:
        if kind == 'gstart':
            cur = {'g0': int(kv['ev']), 'wheels': []}
            swipes.append(cur)
        elif kind == 'wheel' and cur is not None and kv.get('h') == 'false':
            cur['wheels'].append((int(kv['ev']), int(kv['now']), int(kv['n'])))
        elif kind == 'sent':
            sents.append((int(kv['q']), int(kv['w'])))
        elif kind == 'fbu':
            fbus.append({k: int(v) for k, v in kv.items()})
        elif kind == 'upd':
            upds.append((int(kv['seq']), int(kv['t'])))
        elif kind == 'draw':
            draws.append((int(kv['t']), int(kv['seq'])))
        elif kind == 'ptr':
            ptrs.append((int(kv['ev']), int(kv['now'])))
        elif kind == 'pdraw':  # 预测滚动（scroll-trace-predict.patch）：每次平移量 / 确认量 / 发送量变化时的一帧
            pdraws.append({'t': int(kv['t']), 'sent': int(kv['sent']), 'conf': int(kv['conf']), 'd': float(kv['d']),
                           'strip': float(kv['strip']), 'vish': float(kv['vish'])})

    def first(seq, pred):
        return next((x for x in seq if pred(x)), None)

    def present_after(t):
        return first(present, lambda p: p >= t)

    if starts:  # 只算 mtswipe 那一组快速滑动（慢速量滚动量的那两次不算）
        swipes = [s for s in swipes if any(st - 50_000_000 <= s['g0'] <= st + (mt_dur_ms + 150) * 1_000_000 for st in starts)]
    rows = []
    for i, s in enumerate(swipes):
        if not s['wheels']:
            continue
        e0, now0, _ = s['wheels'][0]
        w = first(sents, lambda x: x[0] >= now0)
        f = first(fbus, lambda x: w is not None and x['recv'] >= w[1])
        u = first(upds, lambda x: f is not None and x[1] >= f['dec'])
        d = first(draws, lambda x: u is not None and x[1] >= u[0])
        r = {'notches': sum(abs(n) for _, _, n in s['wheels'])}
        # 手指在屏上那段时间发出的格数（不含松手后的惯性）：mtswipe 的起点 + 时长 + 输入批处理与发送节流的余量
        if starts:
            st = first(starts[::-1], lambda x: x <= s['g0'] + 50_000_000)
            if st is not None:
                r['finger_notches'] = sum(abs(n) for _, now, n in s['wheels'] if now <= st + (mt_dur_ms + 80) * 1_000_000)
        # 预测滚动：本地画面第一次动、帧到达时的校正量、空条带
        if pdraws:
            end = swipes[i + 1]['g0'] if i + 1 < len(swipes) else 1 << 62
            win = [x for x in pdraws if s['g0'] <= x['t'] < end]
            before = [x for x in pdraws if x['t'] < s['g0']]
            moved = first(win, lambda x: x['d'] != 0)
            if moved:
                r['local_drawn'] = (moved['t'] - e0) / 1e6
                pm = present_after(moved['t'])
                if pm is not None:
                    r['local_shown'] = (pm - e0) / 1e6
            prev = before[-1] if before else (win[0] if win else None)
            corr = 0.0
            travel = 0
            for x in win:
                if prev is not None:
                    dd = (x['conf'] + x['d']) - (prev['conf'] + prev['d'])
                    ds = x['sent'] - prev['sent']
                    corr += abs(dd - ds)
                    travel += abs(ds)
                prev = x
            if travel:
                r['corr_px'] = corr
                r['corr_ratio'] = corr / travel
            if win:
                top = max(win, key=lambda x: x['strip'])
                r['strip_px'] = top['strip']
                r['strip_frac'] = top['strip'] / top['vish'] if top['vish'] else 0.0
        if w and f and d:
            r.update(A=(w[1] - e0) / 1e6, B=(f['recv'] - w[1]) / 1e6, C=(d[0] - f['recv']) / 1e6,
                     C_wait=f.get('wait', 0) / 1e6, C_decode=(f['dec'] - f['recv'] - f.get('wait', 0)) / 1e6,
                     to_first_wheel=(e0 - s['g0']) / 1e6, drawn=(d[0] - e0) / 1e6)
            p = present_after(d[0])
            if p is not None:
                r.update(D=(p - d[0]) / 1e6, total=(p - e0) / 1e6, felt=(p - s['g0']) / 1e6)
            else:
                r.update(total=(d[0] - e0) / 1e6, felt=(d[0] - s['g0']) / 1e6)
        rows.append(r)
    prow = []
    for e, now in ptrs:
        d = first(draws, lambda x: x[0] >= now)
        if d:
            x = {'A': (now - e) / 1e6, 'drawn': (d[0] - e) / 1e6}
            p = present_after(d[0])
            if p is not None:
                x['shown'] = (p - e) / 1e6
            prow.append(x)
    big = [(f['dec'] - f['recv']) / 1e6 for f in fbus]
    gaps = [(b['recv'] - a['recv']) / 1e6 for a, b in zip(fbus, fbus[1:]) if (b['recv'] - a['recv']) < 1e9]
    keys = ('to_first_wheel', 'A', 'B', 'C', 'C_wait', 'C_decode', 'D', 'drawn', 'total', 'felt', 'notches', 'finger_notches',
            'local_drawn', 'local_shown', 'corr_px', 'corr_ratio', 'strip_px', 'strip_frac')
    return {
        'swipes': len(rows),
        'seg': {k: summ([r[k] for r in rows if k in r]) for k in keys},
        'pointer': {k: summ([r[k] for r in prow if k in r]) for k in ('A', 'drawn', 'shown')},
        'fbu': {'n': len(fbus), 'recv_to_decoded': summ(big), 'kb': summ([f.get('bytes', 0) / 1024 for f in fbus]),
                'interval_while_scrolling': summ([g for g in gaps if g < 600])},
        'present_frames': len(present),
    }


def fmt(v, unit=''):
    return '-' if v is None else f'{v:.0f}{unit}'


def print_trace(t):
    names = [('to_first_wheel', '手指起滑→第一批滚轮'), ('A', 'A 事件→PointerEvent 上线'), ('B', 'B 上线→收到 FBU'),
             ('C', 'C 收到 FBU→画出'), ('C_wait', '  其中等网络数据'), ('C_decode', '  其中解码'), ('D', 'D 画出→上屏'),
             ('total', '事件→上屏'), ('felt', '手指起滑→画面第一次动')]
    print(f"滑动次数 {t['swipes']}（上屏帧 {t['present_frames']}）")
    for k, n in names:
        s = t['seg'][k]
        print(f"  {n:<24} p50 {fmt(s['p50']):>5} ms  p90 {fmt(s['p90']):>5} ms  (n={s['n']})")
    print(f"  每次滑动格数（含惯性）p50 {fmt(t['seg']['notches']['p50'])}；手指在屏上时 p50 {fmt(t['seg']['finger_notches']['p50'])}")
    f = t['fbu']
    print(f"  大面积更新 {f['n']} 次：收→解码完 p50 {fmt(f['recv_to_decoded']['p50'])} ms，每次 {fmt(f['kb']['p50'])} KB，"
          f"滚动中两次更新间隔 p50 {fmt(f['interval_while_scrolling']['p50'])} ms")
    g = t['seg']
    if g['local_drawn']['n']:
        print(f"  预测滚动：事件→本地画面动（画出）p50 {fmt(g['local_drawn']['p50'])}/p90 {fmt(g['local_drawn']['p90'])} ms，"
              f"（上屏）p50 {fmt(g['local_shown']['p50'])}/p90 {fmt(g['local_shown']['p90'])} ms")
        print(f"            每次滑动校正量 p50 {fmt(g['corr_px']['p50'])}/p90 {fmt(g['corr_px']['p90'])} px，"
              f"占滚动量 p50 {g['corr_ratio']['p50'] * 100:.1f}%/p90 {g['corr_ratio']['p90'] * 100:.1f}%；"
              f"空条带最大 p50 {fmt(g['strip_px']['p50'])}/p90 {fmt(g['strip_px']['p90'])} px"
              f"（可见高度的 {g['strip_frac']['p90'] * 100:.0f}%）")
    p = t['pointer']
    if p['A']['n']:
        print(f"  单指移动 n={p['A']['n']}：事件→PointerEvent p50 {fmt(p['A']['p50'])}/p90 {fmt(p['A']['p90'])} ms；"
              f"事件→本地指针上屏 p50 {fmt(p['shown']['p50'])}/p90 {fmt(p['shown']['p90'])} ms")


def shift(a_path, b_path, box=None, max_shift=700):
    import numpy as np, subprocess

    def gray(p):
        raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', p, '-f', 'rawvideo', '-pix_fmt', 'gray', '-'],
                             capture_output=True, check=True).stdout
        dims = subprocess.run(['ffprobe', '-v', 'error', '-show_entries', 'stream=width,height', '-of', 'csv=p=0', p],
                              capture_output=True, text=True, check=True).stdout.strip().split(',')
        w, h = int(dims[0]), int(dims[1])
        return np.frombuffer(raw, dtype=np.uint8).reshape(h, w).astype(np.int16)

    a, b = gray(a_path), gray(b_path)
    if box:
        x0, y0, x1, y1 = box
        a, b = a[y0:y1, x0:x1:2], b[y0:y1, x0:x1:2]
    h = a.shape[0]
    best, best_s = None, 0
    for s in range(-max_shift, max_shift + 1):
        if h - abs(s) < h // 4:
            continue
        # b[y] == a[y - s]：内容下移 s
        aa = a[max(0, -s):h - max(0, s)]
        bb = b[max(0, s):h - max(0, -s)]
        score = float(np.abs(aa - bb).mean())
        if best is None or score < best - 1e-9:
            best, best_s = score, s
    return best_s, best


def compare(paths, labels=None, probe=None):
    ts = [json.load(open(p)) for p in paths]
    labels = labels or [p.rsplit('/', 1)[-1].replace('.json', '') for p in paths]
    pp = lambda t, k: '-' if not t['seg'].get(k) or t['seg'][k]['p50'] is None else f"{fmt(t['seg'][k]['p50'])} / {fmt(t['seg'][k]['p90'])}"
    pct = lambda t, k: '-' if not t['seg'].get(k) or t['seg'][k]['p50'] is None else \
        f"{t['seg'][k]['p50'] * 100:.1f}% / {t['seg'][k]['p90'] * 100:.1f}%"
    lines = ['| 指标（p50 / p90） | ' + ' | '.join(labels) + ' |', '| --- |' + ' --- |' * len(ts)]
    row = lambda name, f: lines.append(f'| {name} | ' + ' | '.join(f(t) for t in ts) + ' |')
    row('**① 事件 → 本地画面开始动（onDraw）**', lambda t: pp(t, 'local_drawn') + ' ms' if pp(t, 'local_drawn') != '-' else '—（无预测）')
    row('① 事件 → 本地画面开始动（上屏）', lambda t: pp(t, 'local_shown') + ' ms' if pp(t, 'local_shown') != '-' else '—')
    row('**② 每次滑动的校正量 / 占滚动量**', lambda t: f"{pp(t, 'corr_px')} px；{pct(t, 'corr_ratio')}" if pp(t, 'corr_px') != '-' else '—')
    row('每次滑动可见空条带最大高度', lambda t: f"{pp(t, 'strip_px')} px（≤ 可见高度 {t['seg']['strip_frac']['p90'] * 100:.0f}%）"
        if t['seg'].get('strip_frac') and t['seg']['strip_frac']['p90'] is not None else '—')
    row('手指起滑 → 远端画面第一次动（上屏）', lambda t: pp(t, 'felt') + ' ms')
    row('A 事件 → PointerEvent 上线', lambda t: pp(t, 'A') + ' ms')
    row('B 上线 → 收到 FBU（Mac 出帧 + 链路）', lambda t: pp(t, 'B') + ' ms')
    row('C 收到 FBU → 画出', lambda t: pp(t, 'C') + ' ms')
    row('D 画出 → 上屏', lambda t: pp(t, 'D') + ' ms')
    row('每次滑动发出的格数（手指在屏上 / 含惯性）', lambda t: f"{fmt(t['seg']['finger_notches']['p50'])} / {fmt(t['seg']['notches']['p50'])}")
    row('单指移动：事件 → 本地指针上屏', lambda t: f"{fmt(t['pointer']['shown']['p50'])} / {fmt(t['pointer']['shown']['p90'])} ms")
    row('**两指慢速滑 400 px，静置 1.5 s → 屏上内容移动**', lambda t: f"{t['scroll_check']['moved_px']} px（{t['scroll_check']['ratio']:.2f} 倍）"
        if 'scroll_check' in t else '-')
    out = '\n'.join(lines)
    if probe:
        out += '\n\nMac 端（JVM 直连探针，同一隧道）：\n\n```\n' + ''.join(l.split('[scroll] ', 1)[1] for l in open(probe) if '[scroll]' in l) + '```\n'
    return out


def main():
    a = sys.argv[1:]
    opt = lambda name: a[a.index(name) + 1] if name in a else None
    if not a:
        print(__doc__)
        return
    if a[0] == 'trace':
        t = trace(a[1], opt('--sf'), opt('--mt'), int(opt('--mt-dur') or 250))
        if opt('--json'):
            old = json.load(open(opt('--json'))) if '--keep' in a else {}
            old.update(t)
            json.dump(old, open(opt('--json'), 'w'), ensure_ascii=False, indent=1)
        print_trace(t)
    elif a[0] == 'shift':
        box = tuple(int(x) for x in opt('--box').split(',')) if opt('--box') else None
        s, score = shift(a[1], a[2], box)
        print(s)
    elif a[0] == 'compare':
        paths = [x for x in a[1:] if x.endswith('.json')]
        labels = opt('--labels').split(',') if opt('--labels') else None
        print(compare(paths, labels, opt('--probe')))


if __name__ == '__main__':
    main()
