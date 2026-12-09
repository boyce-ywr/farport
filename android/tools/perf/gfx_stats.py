#!/usr/bin/env python3
"""解析 `dumpsys gfxinfo <pkg> framestats` 的输出，算一个场景的帧统计（JSON 打到 stdout）。

用法：gfx_stats.py <framestats.txt>...   多份按顺序给（framestats 每次只吐最近约 120 帧，长场景要分段 dump），
       同一帧按 IntendedVsync 去重；系统统计（Janky frames 等，reset 以来累计）取最后一份。

每帧耗时 = FrameCompleted − IntendedVsync（与 gfxinfo 自己的直方图口径一致，含渲染线程）。Flags ≠ 0 的帧
（窗口首帧、布局变化等）按官方说明剔除。分段（全部取 p50 / p90，单位 ms）：
  input   HandleInputStart → AnimationStart        触摸事件分发（Compose 的滚动增量在这里应用）
  anim    AnimationStart → PerformTraversalsStart  Choreographer 动画回调（Compose 重组在这里）
  layout  PerformTraversalsStart → DrawStart       measure / layout（LazyColumn 新出现的项在这里组合）
  draw    DrawStart → SyncQueued                   UI 线程录制显示列表
  render  SyncStart → FrameCompleted               渲染线程（含 GPU 等待）
「掉帧」按 60 Hz 预算算：耗时 > 16.67 ms 记一帧掉帧；另给 > 33.3 ms（掉两帧以上）的比例。
系统自己的 Janky frames 按设备的真实刷新率算（redroid 是 15 Hz，预算 66.7 ms），一并原样带出。
"""
import json, re, sys

BUDGET = 1000.0 / 60


def pct(xs, p):
    if not xs:
        return 0.0
    s = sorted(xs)
    k = min(len(s) - 1, max(0, int(round(p / 100.0 * (len(s) - 1)))))
    return s[k]


def parse(text):
    frames = []
    blocks = text.split('---PROFILEDATA---')
    for b in blocks[1::2]:
        lines = [l for l in b.strip().splitlines() if l.strip()]
        if not lines:
            continue
        head = lines[0].rstrip(',').split(',')
        idx = {k: i for i, k in enumerate(head)}
        for l in lines[1:]:
            v = l.rstrip(',').split(',')
            try:
                row = {k: int(v[i]) for k, i in idx.items()}
            except (ValueError, IndexError):
                continue
            frames.append(row)
    return frames


def summarize(frames, sys_text=''):
    # 偶尔有一帧的 FrameCompleted 是无效值（差出几十秒），按 5 秒上限剔除
    ok = [f for f in frames if f.get('Flags', 0) == 0 and 0 < f['FrameCompleted'] - f['IntendedVsync'] < 5e9 and f['IntendedVsync'] > 0]
    ms = lambda a, b: [(f[b] - f[a]) / 1e6 for f in ok if f[b] >= f[a] > 0]
    total = ms('IntendedVsync', 'FrameCompleted')
    out = {
        'frames': len(ok),
        'jank16_pct': round(100.0 * sum(1 for x in total if x > BUDGET) / max(1, len(total)), 2),
        'jank33_pct': round(100.0 * sum(1 for x in total if x > 2 * BUDGET) / max(1, len(total)), 2),
        'p50': round(pct(total, 50), 2), 'p90': round(pct(total, 90), 2),
        'p99': round(pct(total, 99), 2), 'max': round(max(total) if total else 0, 2),
    }
    for name, a, b in [('input', 'HandleInputStart', 'AnimationStart'), ('anim', 'AnimationStart', 'PerformTraversalsStart'),
                       ('layout', 'PerformTraversalsStart', 'DrawStart'), ('draw', 'DrawStart', 'SyncQueued'),
                       ('render', 'SyncStart', 'FrameCompleted')]:
        xs = ms(a, b)
        out[name] = [round(pct(xs, 50), 2), round(pct(xs, 90), 2)]
    m = re.search(r'Janky frames: (\d+) \(([\d.]+)%\)', sys_text)
    if m:
        out['sys_janky'] = '%s (%s%%)' % (m.group(1), m.group(2))
    m = re.search(r'Total frames rendered: (\d+)', sys_text)
    if m:
        out['sys_frames'] = int(m.group(1))
    for k in ['50th', '90th', '99th']:
        m = re.search(k + r' percentile: (\d+)ms', sys_text)
        if m:
            out['sys_' + k] = int(m.group(1))
    return out


if __name__ == '__main__':
    seen, frames, last = set(), [], ''
    for path in sys.argv[1:]:
        last = open(path).read()
        for f in parse(last):
            if f['IntendedVsync'] not in seen:
                seen.add(f['IntendedVsync'])
                frames.append(f)
    print(json.dumps(summarize(frames, last)))
