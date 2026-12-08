package com.ywr.farport.feature.files.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfSearchTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun findIsCaseInsensitiveAndNonOverlapping() {
        assertEquals(listOf(0..3, 13..16), PdfSearch.find("The cat. And the end", "the"))
        assertEquals(listOf(0..3, 13..16), PdfSearch.find("The cat. And the end", "THE"))
        assertEquals(listOf(0..2, 2..4), PdfSearch.find("aaaa", "aa"))
        assertTrue(PdfSearch.find("abc", "   ").isEmpty())
        assertTrue(PdfSearch.find("", "x").isEmpty())
        assertEquals("正则元字符按字面量", listOf(4..9), PdfSearch.find("see (1.1) here", "(1.1)"))
        assertTrue(PdfSearch.find("see 1a1 here", "1.1").isEmpty())
        assertEquals("中文", listOf(2..4), PdfSearch.find("这是目录页", "目录"))
    }

    @Test fun whitespaceInQueryMatchesLineBreaks() {
        val text = "with the brown\nfox and friends"
        val hits = PdfSearch.find(text, "brown fox")
        assertEquals(1, hits.size)
        assertEquals("brown\nfox", text.substring(hits[0].first, hits[0].last))
    }

    @Test fun snippetHasContextAndEllipses() {
        val text = "0123456789 the quick brown fox jumps over\nthe lazy dog 0123456789"
        val s = text.indexOf("fox")
        val (pre, hit, post) = PdfSearch.snippet(text, s, s + 3, radius = 10)
        assertEquals("fox", hit)
        assertTrue(pre.startsWith("…"))
        assertTrue(pre.endsWith("brown "))
        assertTrue(post.endsWith("…"))
        assertTrue("换行压成空格", !post.contains('\n'))
        val (p2, _, p3) = PdfSearch.snippet("fox", 0, 3)
        assertEquals("", p2)
        assertEquals("", p3)
    }

    @Test fun cursorWrapsAndStartsFromReadingPosition() {
        var r = SearchResults("x")
        assertNull(r.currentHit)
        assertEquals(-1, r.firstFrom(0))
        r = r.append(listOf(SearchHit(1, 0, 1), SearchHit(1, 5, 6))).append(listOf(SearchHit(4, 2, 3)))
        assertEquals(3, r.size)
        assertEquals("阅读到第 3 页（下标 2）：下一处在第 5 页", 2, r.firstFrom(2))
        assertEquals("已经过了最后一处：绕回第一处", 0, r.firstFrom(9))
        r = r.select(r.firstFrom(0))
        assertEquals(SearchHit(1, 0, 1), r.currentHit)
        r = r.next().next()
        assertEquals(4, r.currentHit?.page)
        r = r.next()
        assertEquals("末尾绕回开头", 0, r.current)
        r = r.prev()
        assertEquals("开头往前绕到末尾", 2, r.current)
        assertEquals(2, r.onPage(1).size)
        assertTrue(r.onPage(3).isEmpty())
        assertEquals("没选中时「上一个」从最后一个开始", 2, SearchResults("x", r.hits).prev().current)
    }

    @Test fun searchingARealPdfFindsHitsAcrossPagesWithBoxes() {
        PdfTextLayer.open(TestPdfs.write(tmp.newFile("s.pdf"))).use { layer ->
            val hits = (0 until layer.pageCount).flatMap { p ->
                PdfSearch.find(layer.pageText(p).text, "brown fox").map { SearchHit(p, it.first, it.last) }
            }
            // 第 1 页同一行；第 2 页跨行（"the brown" / "fox and friends."）
            assertEquals(listOf(0, 1), hits.map { it.page })
            val r = SearchResults("brown fox", hits).select(0).next()
            val h = r.currentHit ?: error("no hit")
            val page = layer.pageText(h.page)
            val rects = page.rects(h.start, h.end)
            assertEquals("跨行命中高亮成两个框", 2, rects.size)
            assertTrue(rects[1].top > rects[0].top)
            // 大小写不敏感
            assertEquals(1, PdfSearch.find(layer.pageText(2).text, "the end").size)
        }
    }
}
