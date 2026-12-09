#!/usr/bin/env python3
"""把几次 bench.sh 的结果合并成「前 / 后」对照表（Markdown 打到 stdout）。

用法：compare.py --before <目录>... --after <目录>... [--scenarios hosts,edge,files,tabs,sheet,term]

同一组（前 或 后）的多次运行：帧数据合并后再算分位数（不是把每次的 p90 取平均）；PSS 取各次峰值里的最大值；
带 -t 跑过的，再从 trace 摘要里取 LazyColumn 每新出现一项的组合 / 测量耗时（compose:lazy:prefetch:*，各次的加权平均）。
"""
import argparse, glob, json, os, re, sys
sys.dont_write_bytecode = True

HERE = os.path.dirname(os.path.abspath(__file__))
NAMES = {'hosts': '终端页主机列表（40 台）', 'edge': '主机列表拖过两端（含回弹）', 'files': '文件列表（5000 项）',
         'tabs': '会话标签条横滑（30 个）', 'sheet': '「全部会话」面板（30 个）', 'term': '终端 scrollback（10 万行）'}
BUDGET = 1000.0 / 60


def stats(dirs, s):
    files = []
    for d in dirs:
        files += sorted(glob.glob(os.path.join(d, s + '.fs.*')))
    if not files:
        return None
    sys.path.insert(0, HERE)
    import gfx_stats
    frames, seen, last = [], set(), ''
    for f in files:
        last = open(f).read()
        for fr in gfx_stats.parse(last):
            k = (f.split('/')[-2], fr['IntendedVsync'])
            if k not in seen:
                seen.add(k)
                frames.append(fr)
    j = gfx_stats.summarize(frames, '')
    pss = []
    for d in dirs:
        p = os.path.join(d, s + '.pss.max')
        if os.path.exists(p) and open(p).read().strip():
            pss.append(int(open(p).read().strip()))
    j['pss_mb'] = max(pss) / 1024 if pss else 0
    item = {}
    for d in dirs:
        p = os.path.join(d, s + '.trace.md')
        if not os.path.exists(p):
            continue
        for line in open(p):
            m = re.match(r'compose:lazy:prefetch:(compose|measure)\s+(\d+)\s+([\d.]+)', line)
            if m:
                n, tot = int(m.group(2)), float(m.group(3))
                a = item.setdefault(m.group(1), [0, 0.0])
                a[0] += n
                a[1] += tot
    j['item_ms'] = {k: v[1] / v[0] for k, v in item.items() if v[0]}
    return j


def row(name, j):
    it = j['item_ms']
    per = '%.2f + %.2f' % (it.get('compose', 0), it.get('measure', 0)) if it else '–'
    return '| %s | %d | %.1f%% | %.1f%% | %.1f | %.1f | %.1f | %.1f / %.1f / %.1f | %.1f | %s | %.0f |' % (
        name, j['frames'], j['jank16_pct'], j['jank33_pct'], j['p50'], j['p90'], j['p99'],
        j['input'][1], j['anim'][1], j['draw'][1], j['render'][1], per, j['pss_mb'])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--before', nargs='+', required=True)
    ap.add_argument('--after', nargs='+', required=True)
    ap.add_argument('--scenarios', default='hosts,edge,files,tabs,sheet,term')
    o = ap.parse_args()
    head = ('| 场景 | 帧数 | 掉帧 >16.7ms | >33.3ms | p50 | p90 | p99 | UI 线程 p90 输入/动画/录制 | 渲染线程 p90 | 每新项 组合+测量 ms | PSS 峰值 MB |\n'
            '|---|---|---|---|---|---|---|---|---|---|---|')
    out = {}
    for label, dirs in [('优化前', o.before), ('优化后', o.after)]:
        print('### %s（%d 次合并：%s）\n' % (label, len(dirs), ', '.join(os.path.basename(d.rstrip('/')) for d in dirs)))
        print(head)
        for s in o.scenarios.split(','):
            j = stats(dirs, s)
            if j:
                out.setdefault(s, {})[label] = j
                print(row(NAMES.get(s, s), j))
        print()
    print('### 对照\n')
    print('| 场景 | 掉帧 >16.7ms 前→后 | p90 前→后 | p99 前→后 | 每新项 组合+测量 前→后 | PSS 峰值 前→后 |')
    print('|---|---|---|---|---|---|')
    for s, v in out.items():
        a, b = v.get('优化前'), v.get('优化后')
        if not (a and b):
            continue
        ia = sum(a['item_ms'].values()) if a['item_ms'] else 0
        ib = sum(b['item_ms'].values()) if b['item_ms'] else 0
        print('| %s | %.1f%% → %.1f%% | %.1f → %.1f | %.1f → %.1f | %s | %.0f → %.0f MB (%+.0f%%) |' % (
            NAMES.get(s, s), a['jank16_pct'], b['jank16_pct'], a['p90'], b['p90'], a['p99'], b['p99'],
            ('%.2f → %.2f ms' % (ia, ib)) if ia and ib else '–',
            a['pss_mb'], b['pss_mb'], 100.0 * (b['pss_mb'] - a['pss_mb']) / a['pss_mb'] if a['pss_mb'] else 0))


if __name__ == '__main__':
    main()
