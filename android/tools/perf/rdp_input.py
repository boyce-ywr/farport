#!/usr/bin/env python3
"""从带 rdp-input.patch 的 QA 包的 logcat 取逐事件样本；不发输入，不读取按键内容。"""
import argparse
import csv
import math
import re
import sys


LINE = re.compile(r"\bRdpInputSample\s*:\s*start_ns=(\d+) end_ns=(\d+)\s*$")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('log', help='本次单一 RDP 会话、单进程的 adb logcat -v threadtime 输出')
    parser.add_argument('--expected', type=int, required=True, help='实际投送的独立输入次数')
    args = parser.parse_args()
    if args.expected < 0:
        parser.error('--expected 不可为负数')
    samples = []
    writer = csv.writer(sys.stdout, lineterminator='\n')
    writer.writerow(('start_ns', 'end_ns', 'latency_ms'))
    with open(args.log, encoding='utf-8') as stream:
        for line in stream:
            m = LINE.search(line)
            if not m:
                continue
            start, end = map(int, m.groups())
            if end < start or (samples and start <= previous_end):
                parser.error('样本重叠、重复或时钟递减：请只提供一个会话的原始日志')
            previous_end = end
            duration = (end - start) / 1_000_000
            samples.append(duration)
            writer.writerow((start, end, f'{duration:.6f}'))
    if not samples or len(samples) != args.expected:
        print(f'n={len(samples)}, expected={args.expected}; p50=— p90=—（无样本或数量不符）', file=sys.stderr)
        return 1
    samples.sort()
    median, p90 = (samples[math.ceil(len(samples) * p) - 1] for p in (0.5, 0.9))
    print(f'n={len(samples)} p50={median:.3f} ms p90={p90:.3f} ms (nearest rank)', file=sys.stderr)
    return 0


if __name__ == '__main__':
    sys.exit(main())
