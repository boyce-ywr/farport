package com.ywr.farport.feature.files.preview

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.File

/**
 * 单测用的 PDF：用 pdfbox 现造（不进仓库二进制），版面是已知的，好断言坐标。
 * 页面 US Letter（612 × 792 pt），每行 Helvetica 12pt，第 n 行的基线在距页顶 `100 + 20n` pt 处，左边距 72 pt。
 */
object TestPdfs {
    const val W = 612f
    const val H = 792f
    const val LEFT = 72f
    const val FIRST_BASELINE = 100f
    const val LEADING = 20f
    const val SIZE = 12f

    /** 三页、两级目录：Part I > (Chapter 1 > Section 1.1, Chapter 2)，Part II > Chapter 3。 */
    val pages: List<List<String>> = listOf(
        listOf("Chapter 1 Introduction", "The quick brown fox jumps over the lazy dog.", "Section 1.1 Background"),
        listOf("Chapter 2 Methods", "A lazy afternoon with the brown", "fox and friends."),
        listOf("Chapter 3 Results", "Nothing to see here.", "THE END"),
    )

    fun write(file: File, pages: List<List<String>> = this.pages, outline: Boolean = true, rotation: Int = 0): File {
        PDDocument().use { doc ->
            val font = PDType1Font.HELVETICA
            for (lines in pages) {
                val page = PDPage(PDRectangle(W, H))
                page.rotation = rotation
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    lines.forEachIndexed { i, line ->
                        cs.beginText()
                        cs.setFont(font, SIZE)
                        cs.newLineAtOffset(LEFT, H - (FIRST_BASELINE + LEADING * i))
                        cs.showText(line)
                        cs.endText()
                    }
                }
            }
            if (outline) {
                val root = PDDocumentOutline()
                doc.documentCatalog.documentOutline = root
                val part1 = item("Part I", doc.getPage(0), -1)
                val ch1 = item("Chapter 1", doc.getPage(0), (H - 80).toInt())
                ch1.addLast(item("Section 1.1", doc.getPage(0), (H - 130).toInt()))
                part1.addLast(ch1)
                part1.addLast(item("Chapter 2", doc.getPage(1), -1))
                val part2 = item("Part II", doc.getPage(2), -1)
                part2.addLast(item("Chapter 3", doc.getPage(2), -1))
                root.addLast(part1)
                root.addLast(part2)
                part1.openNode()
                root.openNode()
            }
            doc.save(file)
        }
        return file
    }

    private fun item(title: String, page: PDPage, top: Int): PDOutlineItem = PDOutlineItem().apply {
        this.title = title
        destination = PDPageXYZDestination().apply {
            setPage(page)
            if (top >= 0) this.top = top
        }
    }

    /** 第 [line] 行基线（归一化，自上而下）。 */
    fun baseline(line: Int): Float = (FIRST_BASELINE + LEADING * line) / H
}
