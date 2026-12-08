#!/usr/bin/env python3
"""生成「预览增强」（PDF 目录 / 文本 / 搜索、图片视频连续浏览、HTML 刷新与 PC 模式）联调素材。

用法：
    python3 tools/preview_fixtures.py /tmp/fp-preview
    adb -s 127.0.0.1:5570 shell mkdir -p /sdcard/fp-preview
    adb -s 127.0.0.1:5570 push /tmp/fp-preview/. /sdcard/fp-preview/

产出：
- outline-demo.pdf      60 页，三级目录（Part > Chapter > Section，含中文标题），第 2 页是中文正文
                        （非嵌入的 STSong-Light + UniGB-UCS2-H，同时验证 pdfbox 的 CMap 资源）；
                        关键词 lighthouse 散布在若干页，用来测搜索；仓库里留了一份在 docs/preview-shots/
- search-160p.pdf       160 页、没有目录（测「没有目录 → 缩略图兜底」与 100 页以上的后台搜索）
- gallery/              17 项：15 张图（JPEG / PNG / WebP，横竖不一）+ 2 段视频（ffmpeg 生成，没有 ffmpeg 就跳过）
- html/wide.html        响应式页面（自带 width=device-width 的 viewport），≥ 1000 px 显示双栏「DESKTOP」版面，
                        带同目录的 css 与图片；用来测 PC 模式与刷新
只依赖 Pillow（与 m2_fixtures.py 相同）。
"""
import os
import shutil
import subprocess
import sys

from PIL import Image, ImageDraw

W, H = 595, 842  # A4


def pdf_text(s):
    return '(' + s.replace('\\', '\\\\').replace('(', '\\(').replace(')', '\\)') + ')'


def utf16(s):
    return '<FEFF' + s.encode('utf-16-be').hex().upper() + '>'


def ucs2(s):
    return '<' + s.encode('utf-16-be').hex().upper() + '>'


class Pdf:
    def __init__(self):
        self.objs = []

    def reserve(self):
        self.objs.append(None)
        return len(self.objs)

    def set(self, n, body):
        self.objs[n - 1] = body

    def add(self, body):
        self.objs.append(body)
        return len(self.objs)

    def stream(self, data):
        return self.add('<< /Length %d >>\nstream\n' % len(data.encode('latin-1')) + data + '\nendstream')

    def write(self, path, root):
        out = bytearray(b'%PDF-1.6\n%\xe2\xe3\xcf\xd3\n')
        offsets = []
        for i, body in enumerate(self.objs, 1):
            offsets.append(len(out))
            out += ('%d 0 obj\n' % i).encode() + body.encode('latin-1') + b'\nendobj\n'
        xref = len(out)
        out += ('xref\n0 %d\n0000000000 65535 f \n' % (len(self.objs) + 1)).encode()
        for o in offsets:
            out += ('%010d 00000 n \n' % o).encode()
        out += ('trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n' % (len(self.objs) + 1, root, xref)).encode()
        with open(path, 'wb') as f:
            f.write(out)


LOREM = [
    'The harbour wall runs north for two miles before it meets the old customs house.',
    'Ships waiting for the tide anchor in the roads, their lights steady in the dusk.',
    'Every chart in this volume was redrawn from soundings taken in the winter survey.',
    'Pilots board at the outer buoy; small craft keep to the eastern channel.',
    'The keeper logs wind, visibility and every passing vessel twice a day.',
    'Spring tides cover the causeway; plan crossings with the table on the last page.',
]


def page_lines(n, title):
    lines = [title, '']
    for k in range(18):
        s = LOREM[(n * 3 + k) % len(LOREM)]
        if (n * 7 + k) % 23 == 0:
            s = s.replace('the ', 'the lighthouse ', 1)
        lines.append(s)
    lines.append('')
    lines.append('Page %d' % (n + 1))
    return lines


def build_pdf(path, titles, outline=None, cjk_page=None):
    """titles: 每页标题；outline: [(title, page, top, [children...])]。"""
    p = Pdf()
    catalog = p.reserve()
    pages_obj = p.reserve()
    f1 = p.add('<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>')
    f2 = p.add('<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>')
    desc = p.add('<< /Type /FontDescriptor /FontName /STSong-Light /Flags 6 /FontBBox [-25 -254 1000 880] '
                 '/ItalicAngle 0 /Ascent 880 /Descent -120 /CapHeight 880 /StemV 93 >>')
    cid = p.add('<< /Type /Font /Subtype /CIDFontType0 /BaseFont /STSong-Light '
                '/CIDSystemInfo << /Registry (Adobe) /Ordering (GB1) /Supplement 4 >> /FontDescriptor %d 0 R /DW 1000 >>' % desc)
    f3 = p.add('<< /Type /Font /Subtype /Type0 /BaseFont /STSong-Light-UniGB-UCS2-H /Encoding /UniGB-UCS2-H '
               '/DescendantFonts [%d 0 R] >>' % cid)
    res = '<< /Font << /F1 %d 0 R /F2 %d 0 R /F3 %d 0 R >> >>' % (f1, f2, f3)
    page_ids = []
    for n, title in enumerate(titles):
        if cjk_page is not None and n == cjk_page:
            cs = ['BT /F3 22 Tf 60 770 Td %s Tj ET' % ucs2('第一章　概述：栖远 PDF 预览')]
            body = ['这一页用来验证中文文本层：长按选词、拖动扩展、复制。',
                    '搜索「灯塔」应能命中本页；目录里也有中文标题。',
                    '渲染走系统的 PdfRenderer，文字坐标来自 pdfbox。',
                    '灯塔守护者每天记录两次风向、能见度和过往船只。']
            for i, s in enumerate(body):
                cs.append('BT /F3 14 Tf 60 %d Td %s Tj ET' % (720 - i * 26, ucs2(s)))
            cs.append('BT /F1 11 Tf 60 60 Td %s Tj ET' % pdf_text('Page %d' % (n + 1)))
        else:
            cs = []
            y = 770
            for i, line in enumerate(page_lines(n, title)):
                if line:
                    font = '/F2 20' if i == 0 else '/F1 12'
                    cs.append('BT %s Tf 60 %d Td %s Tj ET' % (font, y, pdf_text(line)))
                y -= 30 if i == 0 else 18
        content = p.stream('\n'.join(cs))
        page_ids.append(p.add('<< /Type /Page /Parent %d 0 R /MediaBox [0 0 %d %d] /Resources %s /Contents %d 0 R >>'
                              % (pages_obj, W, H, res, content)))
    p.set(pages_obj, '<< /Type /Pages /Kids [%s] /Count %d >>' % (' '.join('%d 0 R' % i for i in page_ids), len(page_ids)))

    extra = ''
    if outline:
        root = p.reserve()

        def emit(items, parent):
            ids = [p.reserve() for _ in items]
            total = 0
            for k, (title, page, top, children) in enumerate(items):
                kids, kid_count = emit(children, ids[k]) if children else ([], 0)
                d = ['/Title %s' % (utf16(title) if any(ord(c) > 127 for c in title) else pdf_text(title)),
                     '/Parent %d 0 R' % parent,
                     '/Dest [%d 0 R /XYZ null %s null]' % (page_ids[page], top if top is not None else 'null')]
                if k > 0:
                    d.append('/Prev %d 0 R' % ids[k - 1])
                if k < len(items) - 1:
                    d.append('/Next %d 0 R' % ids[k + 1])
                if kids:
                    # 第一层展开、更深的收起（/Count 正负）
                    d += ['/First %d 0 R' % kids[0], '/Last %d 0 R' % kids[-1], '/Count %d' % (kid_count if parent == root else -kid_count)]
                p.set(ids[k], '<< %s >>' % ' '.join(d))
                total += 1 + (kid_count if parent == root else 0)
            return ids, total

        ids, count = emit(outline, root)
        p.set(root, '<< /Type /Outlines /First %d 0 R /Last %d 0 R /Count %d >>' % (ids[0], ids[-1], count))
        extra = ' /Outlines %d 0 R /PageMode /UseOutlines' % root
    p.set(catalog, '<< /Type /Catalog /Pages %d 0 R%s >>' % (pages_obj, extra))
    p.write(path, catalog)


def outline_demo(path):
    titles = ['Farport PDF preview - outline demo', '']
    outline = [('封面 Cover', 0, None, []), ('第一章 概述（中文）', 1, None, [])]
    page = 2
    for part in range(1, 4):
        part_children = []
        part_page = page
        for ch in range(1, 4):
            ch_children = []
            ch_page = page
            for sec in range(1, 3):
                for _ in range(3 if sec == 1 else 2):
                    titles.append('Part %d - Chapter %d.%d - Section %d.%d.%d' % (part, part, ch, part, ch, sec))
                    page += 1
                ch_children.append(('Section %d.%d.%d' % (part, ch, sec), page - (3 if sec == 1 else 2), 812, []))
            part_children.append(('Chapter %d.%d  %s' % (part, ch, ['Approaches', 'Moorings', 'Tides'][ch - 1]), ch_page, None, ch_children))
        outline.append(('Part %s' % ['I', 'II', 'III'][part - 1], part_page, None, part_children))
    while len(titles) < 60:
        titles.append('Appendix - tables %d' % (len(titles) - 46))
    outline.append(('Appendix 附录', 47, None, []))
    build_pdf(path, titles, outline, cjk_page=1)


def main():
    out = sys.argv[1]
    os.makedirs(os.path.join(out, 'gallery'), exist_ok=True)
    os.makedirs(os.path.join(out, 'html', 'img'), exist_ok=True)

    outline_demo(os.path.join(out, 'outline-demo.pdf'))
    build_pdf(os.path.join(out, 'search-160p.pdf'), ['Survey log %d' % (i + 1) for i in range(160)])

    # 图片 + 视频（文件名决定列表顺序；第 3 项和第 11 项是视频）
    palette = [(224, 150, 74), (88, 166, 255), (86, 211, 100), (210, 99, 99), (180, 140, 255), (240, 200, 80)]
    n = 0
    for i in range(1, 18):
        name = '%02d' % i
        if i in (3, 11):
            if shutil.which('ffmpeg'):
                subprocess.run(['ffmpeg', '-loglevel', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=size=640x360:rate=24:duration=6',
                                '-f', 'lavfi', '-i', 'sine=frequency=440:duration=6', '-c:v', 'libx264', '-pix_fmt', 'yuv420p',
                                '-c:a', 'aac', '-shortest', os.path.join(out, 'gallery', name + '-clip.mp4')], check=True)
                n += 1
            continue
        w, h = (1600, 1000) if i % 3 else (900, 1400)
        c = palette[i % len(palette)]
        img = Image.new('RGB', (w, h), (18, 22, 27))
        d = ImageDraw.Draw(img)
        for x in range(0, w, 100):
            d.line([(x, 0), (x, h)], fill=(34, 41, 50))
        d.ellipse([w // 2 - 260, h // 2 - 260, w // 2 + 260, h // 2 + 260], outline=c, width=14)
        d.text((w // 2 - 40, h // 2 - 10), 'IMAGE %s' % name, fill=(240, 240, 240))
        ext = ['jpg', 'png', 'webp'][i % 3]
        img.save(os.path.join(out, 'gallery', '%s-photo.%s' % (name, ext)), **({'quality': 85} if ext == 'jpg' else {}))
        n += 1
    print('gallery items', n)

    # HTML：响应式页面 + 同目录资源
    img = Image.new('RGB', (640, 200), (40, 60, 90))
    ImageDraw.Draw(img).text((20, 90), 'local image: img/banner.png', fill=(255, 255, 255))
    img.save(os.path.join(out, 'html', 'img', 'banner.png'))
    open(os.path.join(out, 'html', 'style.css'), 'w').write('''
body { font: 16px sans-serif; margin: 0; background: #f6f3ee; color: #222; }
header { background: #2b3440; color: #fff; padding: 12px 16px; }
.cols { display: block; }
.col { padding: 12px 16px; }
.mobile-only { display: block; color: #b25b00; font-weight: bold; }
.desktop-only { display: none; }
@media (min-width: 1000px) {
  .cols { display: flex; }
  .col { flex: 1; border-right: 1px solid #ccc; }
  .mobile-only { display: none; }
  .desktop-only { display: block; color: #0a7d2c; font-weight: bold; }
}
table { border-collapse: collapse; } td { border: 1px solid #999; padding: 4px 10px; }
''')
    open(os.path.join(out, 'html', 'wide.html'), 'w').write('''<!DOCTYPE html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Farport HTML preview</title><link rel="stylesheet" href="style.css"></head>
<body>
<header>Farport HTML preview · revision <b id="rev">1</b></header>
<div class="mobile-only">MOBILE LAYOUT (viewport &lt; 1000px)</div>
<div class="desktop-only">DESKTOP LAYOUT (viewport &ge; 1000px, PC mode)</div>
<div class="cols">
  <div class="col"><h3>Column A</h3><p>%s</p><img src="img/banner.png" width="100%%"></div>
  <div class="col"><h3>Column B</h3><p>%s</p><table><tr><td>1</td><td>2</td><td>3</td><td>4</td><td>5</td><td>6</td></tr></table></div>
  <div class="col"><h3>Column C</h3><p>%s</p></div>
</div>
%s
<p id="ua">User agent (needs scripts on): <noscript>scripts are off</noscript></p>
<script>document.getElementById('ua').textContent = 'User agent: ' + navigator.userAgent + ' · innerWidth ' + window.innerWidth;</script>
</body></html>
''' % (LOREM[0] * 2, LOREM[1] * 2, LOREM[2] * 2, ''.join('<p>Filler paragraph %d. %s</p>' % (i, LOREM[i % 6]) for i in range(40))))
    print('done', out)


if __name__ == '__main__':
    main()
