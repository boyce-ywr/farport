#!/usr/bin/env python3
"""把 `atrace` 的文本输出（systrace 格式）汇总成「主线程 / 渲染线程各段耗时」的小表。

用法：trace_summary.py <trace.txt> <pid> [top=14]

只看 tracing_mark_write 的 B/E 段（同步段），按线程分栈配对（主线程 = tid 与 tgid 相同的那条）；段名里的数字（帧号、id）去掉后再归并。
输出每个线程（主线程 = tid==pid、RenderThread）按「累计耗时」排序的前 N 段：名字、次数、累计 ms、平均 ms、最大 ms。
"""
import collections, re, sys

LINE = re.compile(r'^\s*(.+?)-(\d+)\s+\(\s*(\d+|-+)\).*?\s([\d.]+): tracing_mark_write: ([BE])\|?(\d*)\|?(.*)$')


def norm(name):
    name = re.sub(r'\s+\d+$', '', name.strip())
    return re.sub(r'\d{3,}', '#', name)


def main(path, pid, top):
    stacks = collections.defaultdict(list)
    names = {}
    agg = collections.defaultdict(lambda: [0, 0.0, 0.0])
    span = [None, None]
    main_tid = [None]
    for line in open(path, errors='replace'):
        m = LINE.match(line)
        if not m:
            continue
        comm, tid, tgid, ts, kind, ppid, name = m.groups()
        ts = float(ts) * 1000.0
        # 容器（redroid）里 atrace 显示的是宿主机的 tid/tgid，只有 B|<pid>| / E|<pid>| 里是容器内的 pid
        if ppid != pid:
            continue
        if tid == tgid:
            main_tid[0] = tid
        span[0] = ts if span[0] is None else span[0]
        span[1] = ts
        names[tid] = comm
        if kind == 'B':
            stacks[tid].append((norm(name), ts))
        elif stacks[tid]:
            n, t0 = stacks[tid].pop()
            a = agg[(tid, n)]
            a[0] += 1
            a[1] += ts - t0
            a[2] = max(a[2], ts - t0)
    dur = (span[1] - span[0]) if span[0] is not None else 0
    print('trace window: %.0f ms' % dur)
    for label, pick in [('main', lambda t: t == main_tid[0]), ('RenderThread', lambda t: 'RenderThread' in names.get(t, ''))]:
        rows = sorted(((n, c, tot, mx) for (t, n), (c, tot, mx) in agg.items() if pick(t)), key=lambda r: -r[2])[:top]
        print('\n[%s]' % label)
        print('%-52s %6s %9s %8s %8s' % ('slice', 'count', 'total ms', 'avg ms', 'max ms'))
        for n, c, tot, mx in rows:
            print('%-52s %6d %9.1f %8.2f %8.2f' % (n[:52], c, tot, tot / c, mx))


if __name__ == '__main__':
    main(sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 14)
