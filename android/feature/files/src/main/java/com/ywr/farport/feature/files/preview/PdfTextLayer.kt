package com.ywr.farport.feature.files.preview

import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitRectangleDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageXYZDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.Closeable
import java.io.File
import java.io.Writer
import java.util.Collections
import java.util.IdentityHashMap

/**
 * PDF 的「语义层」：目录、逐页文本与字形坐标。渲染不归它管（那是 `PdfRenderer` 的事，快、出位图），
 * 它只回答「这一页上有哪些字、各在哪」与「目录指向哪一页」。
 *
 * **不是线程安全的**（pdfbox 的 `PDDocument` 不是）：调用方把它限制在一条专用线程上。
 * 逐页文本按 LRU 缓存 [TEXT_CACHE_PAGES] 页（一页通常几 KB～几十 KB 的字形数组）。
 */
class PdfTextLayer private constructor(private val doc: PDDocument) : Closeable {
    val pageCount: Int = doc.numberOfPages

    /** 文档是否加了密（能打开说明是空用户口令，只有所有者口令）。界面上提示一下。 */
    val encrypted: Boolean = doc.isEncrypted

    val outline: List<OutlineNode> by lazy { readOutline(doc) }

    private val cache = object : LinkedHashMap<Int, PageText>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, PageText>?): Boolean = size > TEXT_CACHE_PAGES
    }
    private val stripper = GlyphStripper()

    fun cached(index: Int): PageText? = cache[index]

    /** 第 [index] 页（0 起）的文本层。坏页（内容流解析失败）给空文本，不影响别的页。 */
    fun pageText(index: Int): PageText {
        cache[index]?.let { return it }
        val text = try {
            stripper.extract(doc, index)
        } catch (e: Exception) {
            PageText.EMPTY
        }
        cache[index] = text
        return text
    }

    override fun close() {
        cache.clear()
        doc.close()
    }

    companion object {
        const val TEXT_CACHE_PAGES = 48
        private const val MAX_OUTLINE_NODES = 5000
        private const val MAX_OUTLINE_DEPTH = 24

        /**
         * 打开文档。解析的中间数据先放内存，超过 8 MB 落到临时文件（大扫描件也不会把堆撑爆）。
         * 需要口令（有用户口令）、损坏到 pdfbox 也修不回来、或是证书加密（没带 BouncyCastle）时抛异常——
         * 调用方据此降级：照样渲染，只是没有目录 / 文本。
         */
        fun open(file: File): PdfTextLayer {
            val doc = PDDocument.load(file, "", MemoryUsageSetting.setupMixed(8L * 1024 * 1024))
            return try {
                PdfTextLayer(doc)
            } catch (e: Exception) {
                doc.close()
                throw e
            }
        }

        /** 读目录（带环检测与节点数上限：坏文件的目录链表可能首尾相接）。 */
        internal fun readOutline(doc: PDDocument): List<OutlineNode> {
            val root = doc.documentCatalog.documentOutline ?: return emptyList()
            val seen: MutableSet<COSDictionary> = Collections.newSetFromMap(IdentityHashMap())
            var budget = MAX_OUTLINE_NODES
            val pageIndex = HashMap<COSDictionary, Int>()

            fun indexOf(page: PDPage): Int = pageIndex.getOrPut(page.cosObject) { doc.pages.indexOf(page) }

            fun children(node: PDOutlineNode, depth: Int): List<OutlineNode> {
                if (depth > MAX_OUTLINE_DEPTH) return emptyList()
                val out = ArrayList<OutlineNode>()
                var item: PDOutlineItem? = node.firstChild
                while (item != null && budget > 0) {
                    if (!seen.add(item.cosObject)) break
                    budget--
                    val (page, top) = runCatching { target(doc, item) { indexOf(it) } }.getOrDefault(-1 to -1f)
                    out += OutlineNode(
                        title = item.title?.replace(Regex("\\s+"), " ")?.trim().orEmpty(),
                        page = page,
                        children = children(item, depth + 1),
                        open = item.isNodeOpen,
                        top = top,
                    )
                    item = item.nextSibling
                }
                return out
            }
            return children(root, 0)
        }

        /** 条目指向的（页下标, 页内上沿位置 0..1）；上沿未知为 -1。 */
        private fun target(doc: PDDocument, item: PDOutlineItem, indexOf: (PDPage) -> Int): Pair<Int, Float> {
            var dest = item.destination
            if (dest == null) dest = (item.action as? PDActionGoTo)?.destination
            val pageDest: PDPageDestination = when (dest) {
                is PDNamedDestination -> doc.documentCatalog.findNamedDestinationPage(dest) ?: return -1 to -1f
                is PDPageDestination -> dest
                else -> return -1 to -1f
            }
            val page = pageDest.page ?: pageDest.pageNumber.takeIf { it in 0 until doc.numberOfPages }?.let { doc.getPage(it) }
                ?: return -1 to -1f
            val index = indexOf(page)
            val top = when (pageDest) {
                is PDPageXYZDestination -> pageDest.top
                is PDPageFitWidthDestination -> pageDest.top
                is PDPageFitRectangleDestination -> pageDest.top
                else -> -1
            }
            return index to normalizedTop(page, top)
        }

        /** 目标的 /Top（PDF 用户坐标，原点在左下）→ 自上而下的 0..1。只对没旋转的页算，其余给 -1（跳到页首）。 */
        private fun normalizedTop(page: PDPage, top: Int): Float {
            if (top < 0 || page.rotation % 360 != 0) return -1f
            val box = page.cropBox
            if (box.height <= 0f) return -1f
            return ((box.upperRightY - top) / box.height).coerceIn(0f, 1f)
        }
    }
}

/** 把 pdfbox 的逐字形输出接成 [PageText]：不写文字流，只收字形与 pdfbox 推断出的词 / 行分隔。 */
private class GlyphStripper : PDFTextStripper() {
    private var builder = PageTextBuilder()
    private var rotation = 0

    init {
        sortByPosition = true
        setSuppressDuplicateOverlappingText(true)
    }

    fun extract(doc: PDDocument, index: Int): PageText {
        builder = PageTextBuilder()
        startPage = index + 1
        endPage = index + 1
        writeText(doc, NullWriter)
        return builder.build()
    }

    override fun startPage(page: PDPage) {
        rotation = page.rotation
        super.startPage(page)
    }

    override fun writeString(text: String, textPositions: List<TextPosition>) {
        for (tp in textPositions) {
            val unicode = tp.unicode ?: continue
            builder.glyph(
                unicode,
                GlyphGeometry.normalize(tp.x, tp.y, tp.width, tp.height, tp.fontSizeInPt, tp.pageWidth, tp.pageHeight, rotation),
            )
        }
    }

    override fun writeWordSeparator() = builder.separator(' ')

    override fun writeLineSeparator() = builder.separator('\n')

    private object NullWriter : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) {}
        override fun flush() {}
        override fun close() {}
    }
}
