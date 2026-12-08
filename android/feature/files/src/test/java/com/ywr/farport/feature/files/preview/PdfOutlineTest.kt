package com.ywr.farport.feature.files.preview

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfOutlineTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun outlineOf(file: java.io.File) = PdfTextLayer.open(file).use { it.outline }

    @Test fun multiLevelOutlineIsParsedWithPagesAndTops() {
        val roots = outlineOf(TestPdfs.write(tmp.newFile("a.pdf")))
        assertEquals(listOf("Part I", "Part II"), roots.map { it.title })
        val part1 = roots[0]
        assertEquals(0, part1.page)
        assertEquals(listOf("Chapter 1", "Chapter 2"), part1.children.map { it.title })
        assertEquals(listOf(0, 1), part1.children.map { it.page })
        val section = part1.children[0].children.single()
        assertEquals("Section 1.1", section.title)
        assertEquals(0, section.page)
        // /Top = 792 - 130 → 距页顶 130 pt
        assertEquals(130f / TestPdfs.H, section.top, 1e-4f)
        assertEquals("没写 /Top 的条目", -1f, part1.children[1].top, 0f)
        assertEquals(2, roots[1].children.single().page)
        assertTrue("Part I 在文档里声明了展开", part1.open)
        assertFalse(roots[1].open)
        assertEquals(6, OutlineTree.count(roots))
    }

    @Test fun documentWithoutOutlineGivesEmptyList() {
        assertTrue(outlineOf(TestPdfs.write(tmp.newFile("b.pdf"), outline = false)).isEmpty())
    }

    @Test fun cyclicSiblingChainDoesNotHang() {
        val f = TestPdfs.write(tmp.newFile("c.pdf"))
        // 把 Part II 的 /Next 指回 Part I：坏文件里真有这种首尾相接的链表
        val bad = tmp.newFile("c-bad.pdf")
        PDDocument.load(f).use { doc ->
            val first = doc.documentCatalog.documentOutline.firstChild
            val last = doc.documentCatalog.documentOutline.lastChild
            last.cosObject.setItem(COSName.NEXT, first.cosObject)
            doc.save(bad)
        }
        val roots = outlineOf(bad)
        assertEquals(listOf("Part I", "Part II"), roots.map { it.title })
    }

    @Test fun rowsFollowExpansionState() {
        val roots = outlineOf(TestPdfs.write(tmp.newFile("d.pdf")))
        // 全收起：只有顶层两行
        val collapsed = OutlineTree.rows(roots, emptySet())
        assertEquals(listOf("Part I", "Part II"), collapsed.map { it.node.title })
        assertTrue(collapsed.all { it.expandable && !it.expanded })

        var expanded = OutlineTree.toggle(emptySet(), "0")
        var rows = OutlineTree.rows(roots, expanded)
        assertEquals(listOf("Part I", "Chapter 1", "Chapter 2", "Part II"), rows.map { it.node.title })
        assertEquals(listOf(0, 1, 1, 0), rows.map { it.depth })
        assertEquals("0.0", rows[1].id)
        assertFalse("叶子节点不能展开", rows[2].expandable)

        expanded = OutlineTree.toggle(expanded, "0.0")
        rows = OutlineTree.rows(roots, expanded)
        assertEquals(listOf("Part I", "Chapter 1", "Section 1.1", "Chapter 2", "Part II"), rows.map { it.node.title })
        assertEquals(2, rows[2].depth)

        // 收起父节点：孙子也一起消失，但它自己的展开状态保留
        expanded = OutlineTree.toggle(expanded, "0")
        assertEquals(2, OutlineTree.rows(roots, expanded).size)
        assertTrue("0.0" in expanded)
    }

    @Test fun initialExpansionHonoursDocumentThenSize() {
        val roots = outlineOf(TestPdfs.write(tmp.newFile("e.pdf")))
        assertEquals("文档声明了 Part I 展开", setOf("0"), OutlineTree.initialExpanded(roots))

        val undeclared = listOf(
            OutlineNode("A", 0, listOf(OutlineNode("A1", 0, listOf(OutlineNode("A1a", 1))))),
            OutlineNode("B", 2, listOf(OutlineNode("B1", 3))),
        )
        assertEquals("小目录全展开", setOf("0", "0.0", "1"), OutlineTree.initialExpanded(undeclared))
        assertEquals("大目录只展开第一层", setOf("0", "1"), OutlineTree.initialExpanded(undeclared, smallTree = 3))
    }

    @Test fun currentChapterTracksReadingPosition() {
        val roots = listOf(
            OutlineNode("Intro", 0),
            OutlineNode("Body", 3, listOf(OutlineNode("Part a", 4), OutlineNode("Part b", 9))),
            OutlineNode("External link", -1),
            OutlineNode("Appendix", 20),
        )
        val rows = OutlineTree.rows(roots, setOf("1"))
        fun at(page: Int) = rows.getOrNull(OutlineTree.currentRow(rows, page))?.node?.title
        assertEquals("Intro", at(0))
        assertEquals("Intro", at(2))
        assertEquals("Body", at(3))
        assertEquals("Part a", at(8))
        assertEquals("Part b", at(19))
        assertEquals("Appendix", at(400))
        assertEquals(-1, OutlineTree.currentRow(OutlineTree.rows(listOf(OutlineNode("x", 5)), emptySet()), 1))
    }
}
