#!/usr/bin/env python3
"""终端「内容区外像素不变」的截图断言（靶机 1080×2400@420dpi，要 Pillow）。

用法: statusbar_diff.py <基线.png> <待测.png>
  基线 = 同一个终端会话贴底（没往回翻）时的截图；待测 = 往回翻之后的截图。

- 终端内容区上面的应用状态条 y∈[63,199) 必须与基线逐像素相同（diff_pixels=0），否则退出码 1；
- 顺带报内容区第一条像素行（y=199）上有多少文字像素：>0 说明顶上那行被内容区的边界切开，
  下半截显示在内容区里（半行还在，只是不越界）。

状态条的高度与终端字号无关；换了分辨率 / 密度要改下面两个常量。说明见 docs/terminal-clip.md。
"""
import sys

from PIL import Image

BAR_TOP, BAR_BOTTOM = 63, 199  # 系统状态栏 63 px；应用状态条到 199，内容区从 199 开始

a = Image.open(sys.argv[1]).convert("RGB")
b = Image.open(sys.argv[2]).convert("RGB")
pa, pb = a.load(), b.load()
width, _ = a.size
diff = 0
lo = hi = None
for y in range(BAR_TOP, BAR_BOTTOM):
    for x in range(width):
        if pa[x, y] != pb[x, y]:
            diff += 1
            lo = y if lo is None else lo
            hi = y
bg = pb[width - 8, BAR_BOTTOM]
ink = sum(1 for x in range(width) if pb[x, BAR_BOTTOM] != bg)
span = f" rows={lo}..{hi}" if diff else ""
print(f"statusbar y=[{BAR_TOP},{BAR_BOTTOM}) diff_pixels={diff}{span} | content_first_pixel_row_text_pixels={ink}")
sys.exit(1 if diff else 0)
