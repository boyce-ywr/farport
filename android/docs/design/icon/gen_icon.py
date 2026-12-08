#!/usr/bin/env python3
"""Farport 安卓图标：从 macOS 版（scripts/icon.swift）换算几何，产出候选稿与资源。

唯一的视觉源是 scripts/icon.swift（1024 画布、854 见方的圆角矩形、绿色 prompt + 光标）。
这里把那块 854 见方的「板」映射到自适应图标 108dp 画布中间 72dp 的可见区（18..90），
所有坐标都由这一个映射算出来，不手调。

用法：
  python3 gen_icon.py preview   # 写 candidates.html（候选稿页面，用 headless chrome 导成 PNG）
  python3 gen_icon.py res       # 按最终方案写 app/src/main/res 下的图标资源，以及插画用的 ui/MarkGeometry.kt
"""
import math
import re
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
RES = HERE.parents[2] / "app" / "src" / "main" / "res"

# ---- macOS 版的原始数据（icon.swift，AppKit 坐标 y 朝上，1024 画布） ----
TILE_X, TILE_Y, TILE = 85, 85, 854            # 圆角矩形板
MAC_PROMPT = [(284, 653), (456, 510), (284, 367)]
MAC_CURSOR = [(542, 371), (730, 371)]
MAC_W_PROMPT, MAC_W_CURSOR = 62, 55
BG_TOP = "#263B40"      # NSColor(0.15, 0.23, 0.25)
BG_BOTTOM = "#091217"   # NSColor(0.035, 0.07, 0.09)
GLYPH = "#59E6BD"       # NSColor(0.35, 0.9, 0.74)
GRAD_ANGLE = -70        # NSGradient.draw(in:angle:)，AppKit 角度（逆时针、y 朝上）

# ---- 自适应图标规范 ----
CANVAS, VISIBLE, SAFE = 108.0, 72.0, 66.0
INSET = (CANVAS - VISIBLE) / 2               # 18dp
K = VISIBLE / TILE                           # 1 个 macOS 单位 = 0.08431dp


def tile_coords(pt):
    """AppKit 1024 画布坐标 → 板内坐标（y 朝下，原点在板左上角，0..854）。"""
    x, y = pt
    return x - TILE_X, (TILE_Y + TILE) - y


PROMPT = [tile_coords(p) for p in MAC_PROMPT]   # (199,286) (371,429) (199,572)
CURSOR = [tile_coords(p) for p in MAC_CURSOR]   # (457,568) (645,568)

VARIANTS = {
    # A：严格贴合——比例、位置、线宽全部按 macOS 换算，不做任何调整
    "A": dict(title="A · 严格贴合版", scale=1.00, w_prompt=62, w_cursor=55, gap=0),
    # B：小尺寸可读——线宽 +16%，图形整体放大 6%（抵消加粗后「>」内角变窄），
    #    光标右移 14 单位，让它和「>」下臂之间的留白不因加粗而缩小
    "B": dict(title="B · 小尺寸可读版", scale=1.06, w_prompt=72, w_cursor=64, gap=14),
}
# C：主题化版——monochrome 层沿用 B 的几何（主题化配色是同色系浅底深字 / 深底浅字，
#    对比度比绿配深灰低一截，粗一点的线更稳），预览按系统着色后的样子画
VARIANTS["C"] = dict(VARIANTS["B"], title="C · 主题化版（monochrome 层，系统按壁纸着色）", themed=True)


def glyph(v):
    """返回 (prompt 点列, cursor 点列, prompt 线宽, cursor 线宽)，单位 dp，108 画布坐标。"""
    c = TILE / 2

    def to_dp(p, dx=0.0):
        x, y = p
        x, y = c + (x + dx - c) * v["scale"], c + (y - c) * v["scale"]
        return (INSET + x * K, INSET + y * K)

    prompt = [to_dp(p) for p in PROMPT]
    cursor = [to_dp(p, v["gap"]) for p in CURSOR]
    return prompt, cursor, v["w_prompt"] * v["scale"] * K, v["w_cursor"] * v["scale"] * K


def gradient_line(size=VISIBLE, origin=INSET):
    """NSGradient 的 angle 渐变在一块方形上的起止点（换成 y 朝下的屏幕坐标）。

    AppKit 的 -70° 在 y 朝下的坐标里是 (cos70°, sin70°) 方向：自上偏左往下偏右。
    NSGradient 让渐变线穿过中心、两端刚好覆盖方形的两个角，半长 = L/2·(|cos|+|sin|)。
    """
    a = math.radians(-GRAD_ANGLE)
    dx, dy = math.cos(a), math.sin(a)
    half = size / 2 * (abs(dx) + abs(dy))
    cx = cy = origin + size / 2
    return (cx - dx * half, cy - dy * half), (cx + dx * half, cy + dy * half)


def check_safe(v):
    """所有笔画（含圆头）离画布中心的最远距离，必须 ≤ 33dp（66dp 安全圈）。"""
    prompt, cursor, wp, wc = glyph(v)
    far = max([math.dist(p, (54, 54)) + wp / 2 for p in prompt] +
              [math.dist(p, (54, 54)) + wc / 2 for p in cursor])
    return far


def f(x):
    return f"{x:.2f}".rstrip("0").rstrip(".")


def path_d(points):
    return "M" + " L".join(f"{f(x)},{f(y)}" for x, y in points)


# ---------------------------------------------------------------- 预览（SVG/HTML）

def svg_icon(v, mask="round", px=96, themed=None):
    """可见区 72dp 的图标。mask: round（圆角方）/ circle / none（整块 108 画布 + 安全区标注）。"""
    prompt, cursor, wp, wc = glyph(v)
    (x1, y1), (x2, y2) = gradient_line()
    gid = "g" + re.sub(r"\W", "", f"{id(v)}{mask}{px}{themed or ''}")
    if themed:
        bg_fill, fg = themed
        defs = ""
    else:
        bg_fill, fg = f"url(#{gid})", GLYPH
        defs = (f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{f(x1)}" y1="{f(y1)}" '
                f'x2="{f(x2)}" y2="{f(y2)}"><stop offset="0" stop-color="{BG_TOP}"/>'
                f'<stop offset="1" stop-color="{BG_BOTTOM}"/></linearGradient>')
    shape = {"round": f'<rect x="18" y="18" width="72" height="72" rx="{f(72 * 190 / 854)}"/>',
             "circle": '<circle cx="54" cy="54" r="36"/>',
             "none": '<rect x="0" y="0" width="108" height="108"/>'}[mask]
    view = "0 0 108 108" if mask == "none" else "18 18 72 72"
    guides = ""
    if mask == "none":
        guides = ('<rect x="18" y="18" width="72" height="72" fill="none" stroke="#fff" stroke-opacity=".55" '
                  'stroke-width=".4" stroke-dasharray="2 1.5"/>'
                  '<circle cx="54" cy="54" r="33" fill="none" stroke="#FFD166" stroke-width=".5" '
                  'stroke-dasharray="1.5 1"/>'
                  '<circle cx="54" cy="54" r="36" fill="none" stroke="#fff" stroke-opacity=".35" stroke-width=".4"/>')
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{px}" height="{px}" viewBox="{view}">'
            f'<defs>{defs}<clipPath id="c{gid}">{shape}</clipPath></defs>'
            f'<g clip-path="url(#c{gid})"><rect x="0" y="0" width="108" height="108" fill="{bg_fill}"/>'
            f'<path d="{path_d(prompt)}" fill="none" stroke="{fg}" stroke-width="{f(wp)}" '
            f'stroke-linecap="round" stroke-linejoin="round"/>'
            f'<path d="{path_d(cursor)}" fill="none" stroke="{fg}" stroke-width="{f(wc)}" '
            f'stroke-linecap="round"/></g>{guides}</svg>')


# 通知栏小图标：24dp 画布、20dp 内容区（两边各 2dp 留白），纯白剪影。
def stat_glyph(v):
    prompt, cursor, wp, wc = glyph(v)
    pts = prompt + cursor
    x0 = min(x for x, _ in prompt) - wp / 2
    x1 = max(cursor[1][0] + wc / 2, max(x for x, _ in prompt) + wp / 2)
    y0 = min(y for _, y in prompt) - wp / 2
    y1 = max(y for _, y in pts) + wp / 2
    s = 20 / (x1 - x0)
    ox, oy = 2 - x0 * s, 12 - (y0 + y1) / 2 * s
    m = lambda p: (ox + p[0] * s, oy + p[1] * s)
    # 24dp 的状态栏图标实际只画到 ~17dp：线宽在等比缩放之外再加 12%，免得成一根细丝
    return [m(p) for p in prompt], [m(p) for p in cursor], wp * s * 1.12, wc * s * 1.12


def svg_stat(v, px=24, color="#fff"):
    prompt, cursor, wp, wc = stat_glyph(v)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{px}" height="{px}" viewBox="0 0 24 24">'
            f'<path d="{path_d(prompt)}" fill="none" stroke="{color}" stroke-width="{f(wp)}" '
            f'stroke-linecap="round" stroke-linejoin="round"/>'
            f'<path d="{path_d(cursor)}" fill="none" stroke="{color}" stroke-width="{f(wc)}" '
            f'stroke-linecap="round"/></svg>')


WALL_DARK = "linear-gradient(160deg,#1b2433 0%,#0d1118 55%,#22303a 100%)"
WALL_LIGHT = "linear-gradient(160deg,#f3efe6 0%,#dfe8ea 55%,#f7f3ec 100%)"
# Material You 主题化图标的两套典型配色（浅色：浅底深前景；深色：深底浅前景）
THEMED_LIGHT = ("#D7E8E2", "#1E4D42")
THEMED_DARK = ("#1F2A27", "#A8D5C7")


def home_row(v, wall, label_color, mask, themed=None):
    cells = []
    for name, icon in [("Farport", svg_icon(v, mask, 64, themed)),
                       ("相机", _placeholder("#e9ecef", mask)), ("设置", _placeholder("#5f6b7a", mask)),
                       ("文件", _placeholder("#3c7be0", mask))]:
        cells.append(f'<div class="cell">{icon}<span style="color:{label_color}">{name}</span></div>')
    return f'<div class="home" style="background:{wall}">{"".join(cells)}</div>'


def _placeholder(color, mask):
    r = 'rx="13.4"' if mask == "round" else 'rx="36"'
    return (f'<svg width="64" height="64" viewBox="0 0 72 72"><rect width="72" height="72" {r} '
            f'fill="{color}"/></svg>')


def variant_block(key, v):
    far = check_safe(v)
    prompt, cursor, wp, wc = glyph(v)
    th = v.get("themed")
    tdark, tlight = (THEMED_DARK, THEMED_LIGHT) if th else (None, None)
    big = "".join(f'<div class="sc">{svg_icon(v, m, 160, t)}<span>{n}</span></div>'
                  for m, mn in (("round", "圆角遮罩"), ("circle", "圆形遮罩"))
                  for t, n in ([(tlight, mn + " · 浅色主题"), (tdark, mn + " · 深色主题")] if th else [(None, mn)]))
    scales = "".join(
        f'<div class="sc"><div class="row">{svg_icon(v, "round", dp, tdark)}'
        f'{svg_icon(v, "round", round(dp * 2.625), tdark)}</div>'
        f'<span>{dp}dp<br>1x={dp}px / 420dpi={round(dp * 2.625)}px</span></div>'
        for dp in (48, 72, 108))
    stat = "" if th else "<h3>通知栏小图标（纯白剪影；浅色状态栏下系统着深色）</h3>" + "".join(
        f'<div class="bar" style="background:{bg}">'
        f'{svg_stat(v, 24, fg)}{svg_stat(v, 17, fg)}{svg_stat(v, round(17 * 2.625), fg)}'
        f'<span style="color:{fg}">24dp / 17dp@1x / 17dp@420dpi</span></div>'
        for bg, fg in (("#101418", "#fff"), ("#eef1f3", "#1b1f23")))
    canvas = "" if th else (f'<div class="sc">{svg_icon(v, "none", 216)}<span>108dp 画布'
                            f'（虚线框=72dp 可见区，黄圈=66dp 安全区）</span></div>')
    return f"""
<section id="v{key}">
  <h2>{v['title']}</h2>
  <p class="meta">prompt 线宽 {wp:.2f}dp · 光标线宽 {wc:.2f}dp · 图形最远点距中心 {far:.1f}dp（安全圈半径 33dp）</p>
  <div class="grid">{canvas}{big}</div>
  <h3>壁纸（上：深色壁纸，下：浅色壁纸；左圆角、右圆形）</h3>
  {home_row(v, WALL_DARK, '#f1f3f5', 'round', tdark)}{home_row(v, WALL_DARK, '#f1f3f5', 'circle', tdark)}
  {home_row(v, WALL_LIGHT, '#1b1f23', 'round', tlight)}{home_row(v, WALL_LIGHT, '#1b1f23', 'circle', tlight)}
  <h3>尺度（每格左 1x、右 420dpi 实际像素）</h3>
  <div class="grid">{scales}</div>
  {stat}
</section>"""


PAGE = """<!doctype html><meta charset="utf-8"><title>Farport Android icon candidates</title>
<style>
body{{margin:0;padding:24px 32px;background:#15191d;color:#dde3e8;font:14px/1.5 system-ui,"Noto Sans CJK SC",sans-serif;width:1100px}}
h1{{font-size:22px;margin:0 0 4px}} h2{{font-size:18px;margin:28px 0 2px;color:#59E6BD}} h3{{font-size:14px;margin:18px 0 8px;color:#9aa6b0}}
.meta{{color:#9aa6b0;margin:0}} .grid{{display:flex;gap:28px;flex-wrap:wrap;align-items:flex-end}}
.sc{{display:flex;flex-direction:column;align-items:center;gap:6px}} .sc span{{font-size:12px;color:#9aa6b0;text-align:center}}
.row{{display:flex;gap:14px;align-items:flex-end}}
.home{{display:inline-flex;gap:28px;padding:22px 30px;border-radius:14px;margin:0 12px 12px 0}}
.cell{{display:flex;flex-direction:column;align-items:center;gap:6px;font-size:12px;width:72px}}
.bar{{display:flex;gap:18px;align-items:center;padding:8px 16px;border-radius:8px;margin-bottom:8px;width:520px}}
.bar span{{font-size:12px;opacity:.7}} .mac{{display:flex;gap:24px;align-items:center}}
</style>
<h1>Farport · Android 图标候选稿</h1>
<p class="meta">视觉源：scripts/icon.swift（macOS 版）。几何由 gen_icon.py 换算生成，与 app 资源同源。</p>
<div class="mac"><div class="sc"><img src="macos-reference.svg" width="160"><span>macOS 版（按 icon.swift 复绘）</span></div></div>
{blocks}
"""


def macos_reference():
    """按 icon.swift 原样复绘一份 1024 画布的 SVG，作为对照。"""
    (x1, y1), (x2, y2) = gradient_line(TILE, TILE_X)
    p = [(x, 1024 - y) for x, y in MAC_PROMPT]
    c = [(x, 1024 - y) for x, y in MAC_CURSOR]
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="1024" height="1024" viewBox="0 0 1024 1024">'
            f'<defs><linearGradient id="g" gradientUnits="userSpaceOnUse" x1="{f(x1)}" y1="{f(y1)}" x2="{f(x2)}" '
            f'y2="{f(y2)}"><stop offset="0" stop-color="{BG_TOP}"/><stop offset="1" stop-color="{BG_BOTTOM}"/>'
            f'</linearGradient><filter id="s" x="-10%" y="-10%" width="120%" height="130%">'
            f'<feDropShadow dx="0" dy="10" stdDeviation="14" flood-color="#000" flood-opacity=".35"/></filter></defs>'
            f'<rect x="85" y="85" width="854" height="854" rx="190" fill="url(#g)" filter="url(#s)"/>'
            f'<rect x="85" y="85" width="854" height="854" rx="190" fill="none" stroke="#fff" '
            f'stroke-opacity=".10" stroke-width="3"/>'
            f'<path d="{path_d(p)}" fill="none" stroke="{GLYPH}" stroke-width="62" stroke-linecap="round" '
            f'stroke-linejoin="round"/><path d="{path_d(c)}" fill="none" stroke="{GLYPH}" stroke-width="55" '
            f'stroke-linecap="round"/></svg>')


def write_preview():
    (HERE / "macos-reference.svg").write_text(macos_reference())
    blocks = "".join(variant_block(k, v) for k, v in VARIANTS.items())
    (HERE / "candidates.html").write_text(PAGE.format(blocks=blocks))
    for k, v in VARIANTS.items():   # 单版页面，导 PNG 用
        (HERE / f"candidate-{k}.html").write_text(PAGE.format(blocks=variant_block(k, v)))
    for k, v in VARIANTS.items():
        print(f"{k}: far={check_safe(v):.2f}dp", glyph(v))


# ---------------------------------------------------------------- 资源（vector drawable）

FINAL = "B"   # 最终采用的方案（见 icon-spec.md「结论」）

HEADER = '<?xml version="1.0" encoding="utf-8"?>\n'
GEN = "由 docs/design/icon/gen_icon.py 生成（python3 gen_icon.py res），几何从 scripts/icon.swift 换算，别手改"


def vec(body, comment, size=108, extra_ns=""):
    return (HEADER + f"<!-- {comment}\n     {GEN}。 -->\n"
            f'<vector xmlns:android="http://schemas.android.com/apk/res/android"{extra_ns}\n'
            f'    android:width="{size}dp"\n    android:height="{size}dp"\n'
            f'    android:viewportWidth="{size}"\n    android:viewportHeight="{size}">\n{body}</vector>\n')


def stroke_paths(prompt, cursor, wp, wc, color):
    return (f'    <path\n        android:pathData="{path_d(prompt)}"\n'
            f'        android:strokeColor="{color}"\n        android:strokeWidth="{f(wp)}"\n'
            f'        android:strokeLineCap="round"\n        android:strokeLineJoin="round" />\n'
            f'    <path\n        android:pathData="{path_d(cursor)}"\n'
            f'        android:strokeColor="{color}"\n        android:strokeWidth="{f(wc)}"\n'
            f'        android:strokeLineCap="round" />\n')


def write_res():
    v = VARIANTS[FINAL]
    assert check_safe(v) <= SAFE / 2, "图形超出 66dp 安全区"
    prompt, cursor, wp, wc = glyph(v)
    (x1, y1), (x2, y2) = gradient_line()
    d = RES / "drawable"
    (d / "ic_launcher_background.xml").write_text(vec(
        f'    <path android:pathData="M0,0 H108 V108 H0 Z">\n'
        f'        <aapt:attr name="android:fillColor">\n'
        f'            <gradient\n                android:type="linear"\n'
        f'                android:startX="{f(x1)}"\n                android:startY="{f(y1)}"\n'
        f'                android:endX="{f(x2)}"\n                android:endY="{f(y2)}"\n'
        f'                android:startColor="@color/icon_bg_top"\n'
        f'                android:endColor="@color/icon_bg_bottom" />\n'
        f'        </aapt:attr>\n    </path>\n',
        "应用图标底层：macOS 版的 -70° 渐变（板岩绿灰 → 近黑）。渐变线按 72dp 可见区计算，"
        "两端落在可见区的角上，与 macOS 版的色带位置一致",
        extra_ns='\n    xmlns:aapt="http://schemas.android.com/aapt"'))
    (d / "ic_launcher_foreground.xml").write_text(vec(
        stroke_paths(prompt, cursor, wp, wc, "@color/icon_glyph"),
        f"应用图标前景：绿色 prompt「>」+ 光标横线（方案 {FINAL}）。图形最远点距中心 "
        f"{check_safe(v):.1f}dp，在 66dp 安全圈内"))
    (d / "ic_launcher_monochrome.xml").write_text(vec(
        stroke_paths(prompt, cursor, wp, wc, "#FFFFFFFF"),
        "Android 13+ 主题化图标：与前景同形的单色剪影，颜色由系统按壁纸着色（这里的白色只是占位）"))
    sp, sc, swp, swc = stat_glyph(v)
    (d / "ic_stat_farport.xml").write_text(vec(
        stroke_paths(sp, sc, swp, swc, "#FFFFFFFF"),
        "通知栏小图标：prompt + 光标的纯白剪影（系统只取 alpha）。24dp 画布、20dp 内容区", size=24))
    (d / "ic_splash.xml").write_text(vec(
        f'    <path android:pathData="M54,18 A36,36 0 1 1 54,90 A36,36 0 1 1 54,18 Z">\n'
        f'        <aapt:attr name="android:fillColor">\n'
        f'            <gradient\n                android:type="linear"\n'
        f'                android:startX="{f(x1)}"\n                android:startY="{f(y1)}"\n'
        f'                android:endX="{f(x2)}"\n                android:endY="{f(y2)}"\n'
        f'                android:startColor="@color/icon_bg_top"\n'
        f'                android:endColor="@color/icon_bg_bottom" />\n'
        f'        </aapt:attr>\n    </path>\n'
        + stroke_paths(prompt, cursor, wp, wc, "@color/icon_glyph"),
        "启动画面中央的标记：就是应用图标本身（同一块渐变底 + 同一组 prompt 与光标），"
        "自己画成直径 72 的圆——启动画面的图标区是 108 视口中间 2/3 的圆，系统再裁一次也不变",
        extra_ns='\n    xmlns:aapt="http://schemas.android.com/aapt"'))
    KT.write_text(kotlin_geometry(prompt, cursor, wp, wc, (x1, y1), (x2, y2)))
    print("wrote", sorted(p.name for p in d.glob("ic_*.xml")), KT.name)


KT = HERE.parents[2] / "app" / "src" / "main" / "java" / "com" / "ywr" / "farport" / "ui" / "MarkGeometry.kt"


def kotlin_geometry(prompt, cursor, wp, wc, g0, g1):
    """应用内插画（Illustrations.kt）画同一个标记用的几何：坐标按 72dp 可见区归一到 0..1。"""
    n = lambda v: (v - INSET) / VISIBLE
    pt = lambda p: f"Offset({n(p[0]):.4f}f, {n(p[1]):.4f}f)"
    return f"""package com.ywr.farport.ui

import androidx.compose.ui.geometry.Offset

/**
 * Farport 标记（与应用图标、macOS 版同一个图形）的几何，坐标按图标可见区（圆角板）归一到 0..1。
 * {GEN}。
 *
 * 应用图标的 vector drawable 与这里出自同一组数字：改图形只改 gen_icon.py，再重新生成。
 */
internal object MarkGeometry {{
    /** prompt「>」的三个点（圆头、圆角拐点）。 */
    val prompt = listOf({", ".join(pt(p) for p in prompt)})
    /** 光标横线的两端（圆头）。 */
    val cursor = listOf({", ".join(pt(p) for p in cursor)})
    const val PROMPT_WIDTH = {wp / VISIBLE:.4f}f
    const val CURSOR_WIDTH = {wc / VISIBLE:.4f}f
    /** 圆角板的圆角半径（macOS 版 190 / 854）。 */
    const val CORNER = {190 / TILE:.4f}f
    /** 底色渐变线的起止点（-70°，两端落在板的两个角上；可以超出 0..1）。 */
    val gradientStart = {pt(g0)}
    val gradientEnd = {pt(g1)}
}}
"""


if __name__ == "__main__":
    {"preview": write_preview, "res": write_res}[sys.argv[1]]()
