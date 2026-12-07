#!/usr/bin/env python3
"""生成 M2 文件管理/预览联调用的素材（验收数据就是用这批素材测的，见 docs/m2-files.md）。

用法：
    python3 tools/m2_fixtures.py /tmp/wp-m2-assets
    adb -s 127.0.0.1:5570 shell mkdir -p /sdcard/wp-m2
    adb -s 127.0.0.1:5570 push /tmp/wp-m2-assets/. /sdcard/wp-m2/

产出：50 MB UTF-8 日志、GBK / UTF-16 文本、带 EXIF 方向的 JPEG、1.08 亿像素 JPEG、40 页横竖混排 PDF、
HTML 沙箱测试站点（本地资源 + 外链 + 试图读文件的脚本）、Markdown、zip（含 zip slip 条目）、
GBK 文件名的 zip、未知类型的二进制文件、代码高亮样例。只依赖 Pillow；
音视频与测试 APK 的生成命令见 docs/m2-files.md「靶机联调」。
"""
import sys, os, struct, zlib, random
from PIL import Image, ImageDraw
out = sys.argv[1]
os.makedirs(os.path.join(out, 'site', 'img'), exist_ok=True)

# 1) 50 MB 日志（UTF-8，含中文）
p = os.path.join(out, 'big-50mb.log')
if not os.path.exists(p):
    with open(p, 'wb', buffering=1 << 20) as f:
        n = 0; written = 0
        while written < 50 * 1024 * 1024:
            line = ('2026-12-08 00:%02d:%02d.%03d INFO  [worker-%d] 处理请求 /api/v1/items?id=%07d 耗时 %dms\n'
                    % (n // 60 % 60, n % 60, n % 1000, n % 16, n, n % 97)).encode()
            f.write(line); written += len(line); n += 1
    print('log lines', n)

# 2) GBK / UTF-16 文本
open(os.path.join(out, 'gbk-说明.txt'), 'wb').write(('这是一份 GBK 编码的说明文档。\r\n第二行：中文、标点，以及 ASCII abc 123。\r\n' * 40).encode('gbk'))
open(os.path.join(out, 'utf16-le.txt'), 'wb').write(b'\xff\xfe' + ('UTF-16 LE with BOM：第 %d 行\r\n' * 30 % tuple(range(1, 31))).encode('utf-16-le'))

# 3) 图片：普通 PNG、带 EXIF 方向 6 的 JPEG、1.08 亿像素 JPEG
img = Image.new('RGB', (1600, 1000), (18, 22, 27)); d = ImageDraw.Draw(img)
for i in range(0, 1600, 80): d.line([(i, 0), (i, 1000)], fill=(30, 37, 45))
for i in range(0, 1000, 80): d.line([(0, i), (1600, i)], fill=(30, 37, 45))
d.rectangle([200, 200, 1400, 800], outline=(224, 150, 74), width=6); d.text((240, 240), 'Waypoint M2 test image 1600x1000', fill=(230, 237, 243))
img.save(os.path.join(out, 'site', 'img', 'grid.png')); img.save(os.path.join(out, 'grid.png'))

land = Image.new('RGB', (1200, 800), (40, 60, 90)); d = ImageDraw.Draw(land)
d.polygon([(600, 100), (700, 300), (500, 300)], fill=(224, 150, 74)); d.text((520, 320), 'UP (after EXIF rotate)', fill=(255, 255, 255))
# 存成「相机横着拍、需要顺时针转 90°」的样子：先把正确的图逆时针转 90° 存盘，再打上 Orientation=6
stored = land.rotate(90, expand=True)
exif = Image.Exif(); exif[0x0112] = 6
stored.save(os.path.join(out, 'exif-rotate6.jpg'), exif=exif, quality=85)

huge = os.path.join(out, 'huge-12000x9000.jpg')
if not os.path.exists(huge):
    big = Image.new('RGB', (12000, 9000), (25, 30, 36)); d = ImageDraw.Draw(big)
    for i in range(0, 12000, 500): d.line([(i, 0), (i, 9000)], fill=(224, 150, 74), width=6)
    for i in range(0, 9000, 500): d.line([(0, i), (12000, i)], fill=(88, 166, 255), width=6)
    d.ellipse([4000, 2500, 8000, 6500], outline=(86, 211, 100), width=40)
    big.save(huge, quality=80)
print('huge jpg', os.path.getsize(huge))

# 4) PDF：手写一个 40 页、横竖混排的 PDF（标准 14 字体，无外部依赖）
def pdf(path, pages=40):
    objs = []
    def add(b): objs.append(b); return len(objs)
    font = add(b'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>')
    kids = []; pages_id = len(objs) + 1 + pages * 2  # 先占位：pages 对象排在所有页之后
    for i in range(pages):
        w, h = (842, 595) if i % 5 == 4 else (595, 842)
        lines = ['BT /F1 28 Tf 60 %d Td (Waypoint M2 PDF test - page %d of %d) Tj ET' % (h - 90, i + 1, pages)]
        for k in range(28):
            lines.append('BT /F1 11 Tf 60 %d Td (Line %02d: the quick brown fox jumps over the lazy dog. 0123456789) Tj ET' % (h - 140 - k * 18, k + 1))
        lines.append('0.88 0.59 0.29 RG 4 w 40 40 %d %d re S' % (w - 80, h - 80))
        stream = '\n'.join(lines).encode()
        c = add(b'<< /Length %d >>\nstream\n' % len(stream) + stream + b'\nendstream')
        pg = add(b'<< /Type /Page /Parent %d 0 R /MediaBox [0 0 %d %d] /Contents %d 0 R /Resources << /Font << /F1 %d 0 R >> >> >>' % (pages_id, w, h, c, font))
        kids.append(pg)
    pid = add(b'<< /Type /Pages /Count %d /Kids [%s] >>' % (pages, b' '.join(b'%d 0 R' % k for k in kids)))
    assert pid == pages_id
    cat = add(b'<< /Type /Catalog /Pages %d 0 R >>' % pid)
    buf = bytearray(b'%PDF-1.4\n%\xe2\xe3\xcf\xd3\n'); offs = []
    for i, o in enumerate(objs):
        offs.append(len(buf)); buf += b'%d 0 obj\n' % (i + 1) + o + b'\nendobj\n'
    xref = len(buf); buf += b'xref\n0 %d\n0000000000 65535 f \n' % (len(objs) + 1)
    for o in offs: buf += b'%010d 00000 n \n' % o
    buf += b'trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n' % (len(objs) + 1, cat, xref)
    open(path, 'wb').write(buf)
pdf(os.path.join(out, 'sample-40p.pdf'))

# 5) HTML 站点：本地样式/图片（应加载）+ 外链图片/脚本（应被拦）+ 试图读文件的脚本
open(os.path.join(out, 'site', 'style.css'), 'w').write('body{font-family:sans-serif;background:#f6f4f0;color:#1c1a17;margin:24px}h1{color:#b4552d}.box{border:2px solid #b4552d;padding:12px;border-radius:10px}img{max-width:100%}')
open(os.path.join(out, 'site', 'index.html'), 'w', encoding='utf-8').write('''<!doctype html><html><head><meta charset="utf-8"><title>沙箱测试</title>
<meta name="viewport" content="width=device-width, initial-scale=1">
<link rel="stylesheet" href="style.css"></head><body>
<h1>HTML 沙箱测试页</h1>
<p class="box">这段文字用了同目录的 <code>style.css</code>（赭红标题 + 边框说明本地样式生效）。</p>
<p>同目录图片（应该显示）：</p><img src="img/grid.png" alt="local">
<p>外链图片（应该被拦截，显示不出来）：</p><img src="https://example.com/tracker.png" alt="[外链图片被拦截]" width="120" height="40">
<p>越出目录的图片（应该被拦截）：</p><img src="../grid.png" alt="[越出目录被拦截]" width="120" height="40">
<p><a href="https://example.com/">外部链接（点了不应跳转）</a></p>
<p id="js">JavaScript：未运行</p>
<script>document.getElementById('js').textContent='JavaScript：已运行';
fetch('https://example.com/x').then(()=>{document.getElementById('js').textContent+='；fetch 外网成功（不应该）'}).catch(()=>{document.getElementById('js').textContent+='；fetch 外网被拦截'});
try{var x=new XMLHttpRequest();x.open('GET','file:///sdcard/wp-m2/gbk-说明.txt',false);x.send();document.getElementById('js').textContent+='；读本地文件成功（不应该）'}catch(e){document.getElementById('js').textContent+='；读本地文件被拒绝'}</script>
<script src="https://example.com/evil.js"></script>
</body></html>''')

# 6) Markdown
open(os.path.join(out, 'demo.md'), 'w', encoding='utf-8').write('''# Markdown 渲染测试

正文里有 **粗体**、*斜体*、~~删除线~~、`行内代码`，以及[相对链接](code/Sample.kt)和[外部链接](https://example.com/)。

## 列表

- 无序项一
- 无序项二
  1. 嵌套有序 A
  2. 嵌套有序 B
- [x] 已完成的任务
- [ ] 未完成的任务

> 引用块：D10 文件列表 1 万条目首屏 ≤ 300 ms。
> > 嵌套引用

## 代码块

```kotlin
/* 块注释 */
@Composable
fun Hello(name: String = "世界") {
    val n = 42 // 行注释
    println("你好，$name")
}
```

```json
{"name": "waypoint", "size": 2.5, "ok": true, "x": null}
```

## 表格

| 项 | 红线 | 实测 |
| :-- | --: | :-: |
| release 体积 | ≤ 15 MB | **2.5 MB** |
| 1 万条目首屏 | ≤ 300 ms | `见文档` |

---

## 图片

![本地图片](site/img/grid.png)

![外部图片](https://example.com/a.png)
''')

# 7) zip：普通 + GBK 文件名 + zip slip
import zipfile
with zipfile.ZipFile(os.path.join(out, 'bundle.zip'), 'w', zipfile.ZIP_DEFLATED) as z:
    z.writestr('readme.txt', '压缩包里的说明\n第二行\n')
    z.writestr('docs/guide.md', '# 包内 Markdown\n\n- 一\n- 二\n')
    z.writestr('docs/deep/a/b/c.json', '{"deep": true}')
    z.write(os.path.join(out, 'grid.png'), 'images/grid.png')
    z.writestr('src/Main.kt', 'fun main() { println("hi") }\n')
    z.writestr('../escape.txt', 'zip slip')
# 老 Windows 压缩软件：文件名是 GBK 原始字节、不置 UTF-8 标志（0x800）。
# Python 的 zipfile 遇到非 ASCII 名字会强制转 UTF-8，这里临时换掉它的编码函数。
_orig = zipfile.ZipInfo._encodeFilenameFlags
zipfile.ZipInfo._encodeFilenameFlags = lambda self: (self.filename.encode('gbk'), self.flag_bits & ~0x800)
with zipfile.ZipFile(os.path.join(out, 'gbk-names.zip'), 'w') as zi:
    for name in ['中文目录/说明文档.txt', '中文目录/子目录/数据.csv']:
        zi.writestr(zipfile.ZipInfo(name), '内容'.encode('gbk'))
zipfile.ZipInfo._encodeFilenameFlags = _orig

# 8) 未知类型（二进制）
random.seed(7); open(os.path.join(out, 'firmware.bin'), 'wb').write(b'\x7fELF\x02\x01\x01\x00' + bytes(random.randrange(256) for _ in range(4096)))

# 9) 代码高亮样例
code = os.path.join(out, 'code'); os.makedirs(code, exist_ok=True)
repo = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
import shutil
for src, dst in [('feature/files/src/main/java/com/ywr/waypoint/feature/files/FileTasks.kt', 'Sample.kt'),
                 ('app/src/main/AndroidManifest.xml', 'AndroidManifest.xml'), ('gradlew', 'gradlew.sh')]:
    shutil.copyfile(os.path.join(repo, src), os.path.join(code, dst))
open(os.path.join(code, 'config.json'), 'w').write('{"name":"waypoint","version":3,"modules":[":app",":core:files"],"red_lines":{"apk_mb":15,"list_ms":300},"ok":true,"none":null}\n')
print('ok')
