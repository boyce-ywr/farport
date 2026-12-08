package com.ywr.farport.feature.files.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfTextTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun layer() = PdfTextLayer.open(TestPdfs.write(tmp.newFile("t.pdf")))

    @Test fun pageTextFollowsReadingOrderWithLineBreaks() {
        layer().use { l ->
            assertEquals(3, l.pageCount)
            val t = l.pageText(0).text
            assertEquals(
                "Chapter 1 Introduction\nThe quick brown fox jumps over the lazy dog.\nSection 1.1 Background",
                t,
            )
            assertEquals("THE END", l.pageText(2).text.lines().last())
            assertTrue("缓存命中", l.cached(0) === l.pageText(0))
        }
    }

    @Test fun glyphBoxesLineUpWithTheRenderedPage() {
        layer().use { l ->
            val p = l.pageText(0)
            val i = p.text.indexOf("quick")
            val q = p.box(i) ?: error("no box")
            // 第 2 行（下标 1）左起 "The " 之后；基线 120pt，字号 12pt
            assertEquals(TestPdfs.baseline(1), (q.bottom * TestPdfs.H - TestPdfs.SIZE * 0.22f) / TestPdfs.H, 1e-3f)
            assertTrue("字形框跨过基线", q.top < TestPdfs.baseline(1) && q.bottom > TestPdfs.baseline(1))
            val the = p.box(p.text.indexOf("The")) ?: error("no box")
            assertEquals(TestPdfs.LEFT / TestPdfs.W, the.left, 1e-3f)
            assertTrue("同一行字形从左到右", q.left > the.right)
            // 字形框没有越界
            for (k in p.text.indices) p.box(k)?.let { b -> assertTrue(b.left >= 0f && b.right <= 1f && b.top >= 0f && b.bottom <= 1f) }
            // 分隔符没有字形
            assertEquals(null, p.box(p.text.indexOf('\n')))
        }
    }

    @Test fun hitTestMapsTouchesToCharacters() {
        layer().use { l ->
            val p = l.pageText(0)
            val i = p.text.indexOf("fox")
            val b = p.box(i) ?: error("no box")
            assertEquals("正中字形", i, p.hitTest(b.centerX, b.centerY))
            // 手指落在行尾右侧空白：选中行尾最后一个字（"dog." 的句点）
            val lineEnd = p.text.indexOf("dog.") + 3
            val endBox = p.box(lineEnd) ?: error("no box")
            assertEquals(lineEnd, p.hitTest(0.95f, endBox.centerY))
            // 页面最底下的空白：取最近的字形（最后一行）
            assertEquals(2, p.line(p.hitTest(0.2f, 0.98f)))
            assertEquals(-1, PageText.EMPTY.hitTest(0.5f, 0.5f))
        }
    }

    @Test fun wordSelectionAndRectsPerLine() {
        layer().use { l ->
            val p = l.pageText(0)
            val i = p.text.indexOf("quick") + 2
            val w = p.wordAt(i)
            assertEquals("quick", p.text.substring(w.first, w.last + 1))
            // 跨两行的选区：两个框，各在自己的行上
            val s = p.text.indexOf("lazy")
            val e = p.text.indexOf("Background")
            val rects = p.rects(s, e)
            assertEquals(2, rects.size)
            assertTrue(rects[0].bottom <= rects[1].top + 1e-3f)
            assertEquals("lazy dog.\nSection 1.1", p.slice(s, e))
            // 同一行的选区合成一个框，宽度覆盖所有字形
            val one = p.rects(p.text.indexOf("quick"), p.text.indexOf("fox") + 3)
            assertEquals(1, one.size)
            assertEquals(p.box(p.text.indexOf("quick"))?.left ?: -1f, one[0].left, 1e-6f)
        }
    }

    @Test fun selectionIsOrderIndependent() {
        val sel = TextSelection(page = 0, anchor = 10, focus = 4)
        assertEquals(4, sel.start)
        assertEquals(11, sel.endExclusive)
        assertEquals(TextSelection(0, 4, 10).start, sel.start)
    }

    @Test fun builderSplitsLigaturesAndCollapsesSeparators() {
        val b = PageTextBuilder()
        b.separator(' ') // 开头的分隔符丢掉
        b.glyph("fi", NRect(0.1f, 0.1f, 0.3f, 0.2f))
        b.separator(' ')
        b.separator(' ')
        b.glyph("x", NRect(0.4f, 0.1f, 0.5f, 0.2f))
        b.separator(' ')
        b.separator('\n') // 空格 + 换行 → 换行
        b.glyph("y", NRect(0.1f, 0.3f, 0.2f, 0.4f))
        b.separator('\n') // 末尾的分隔符丢掉
        val t = b.build()
        assertEquals("fi x\ny", t.text)
        assertEquals(0.2f, t.box(0)?.right ?: 0f, 1e-6f)
        assertEquals(0.2f, t.box(1)?.left ?: 0f, 1e-6f)
        assertEquals(1, t.line(t.text.indexOf('y')))
    }

    @Test fun cjkLongPressSelectsSingleCharacter() {
        val b = PageTextBuilder()
        "中文abc".forEachIndexed { i, c -> b.glyph(c.toString(), NRect(i * 0.1f, 0f, i * 0.1f + 0.1f, 0.1f)) }
        val t = b.build()
        assertEquals(1..1, t.wordAt(1))
        assertEquals(2..4, t.wordAt(3))
    }

    @Test fun geometryHandlesRotationAndCropSize() {
        // 没旋转：x / 宽，(基线 - 上伸) / 高
        val r0 = GlyphGeometry.normalize(61.2f, 100f, 10f, 5f, 10f, 612f, 792f, 0)
        assertEquals(0.1f, r0.left, 1e-6f)
        assertEquals((100f - 7.8f) / 792f, r0.top, 1e-6f)
        assertEquals((100f + 2.2f) / 792f, r0.bottom, 1e-6f)
        // 转 90°：显示宽高对调
        val r90 = GlyphGeometry.normalize(79.2f, 61.2f, 10f, 5f, 10f, 612f, 792f, 90)
        assertEquals(0.1f, r90.left, 1e-6f)
        assertEquals((61.2f - 7.8f) / 612f, r90.top, 1e-6f)
        // -90 与 270 等价
        assertEquals(r90, GlyphGeometry.normalize(79.2f, 61.2f, 10f, 5f, 10f, 612f, 792f, -90).copy())
        // 越界的坐标被夹到页面内
        val out = GlyphGeometry.normalize(-5f, 2f, 1000f, 5f, 10f, 612f, 792f, 0)
        assertEquals(0f, out.left, 0f)
        assertEquals(1f, out.right, 0f)
        assertEquals(0f, out.top, 0f)
    }

    @Test fun rotatedPagesStillYieldTextInsideThePage() {
        PdfTextLayer.open(TestPdfs.write(tmp.newFile("r.pdf"), rotation = 90)).use { l ->
            val p = l.pageText(0)
            assertTrue(p.text.contains("quick brown fox"))
            for (k in p.text.indices) p.box(k)?.let { b -> assertTrue(b.left in 0f..1f && b.bottom in 0f..1f) }
        }
    }

    @Test fun brokenFileFailsToOpenSoTheViewerCanDegrade() {
        val f = tmp.newFile("broken.pdf").apply { writeText("%PDF-1.4\nthis is not a pdf at all") }
        val r = runCatching { PdfTextLayer.open(f) }
        assertTrue(r.isFailure)
    }
}
