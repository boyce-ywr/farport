package com.ywr.farport.feature.files.preview

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * PDF 文本层的纯数据模型（不依赖 Android / pdfbox，可单测）。
 *
 * 坐标系：**按页面的显示尺寸归一化到 0..1，左上角为原点，已套用页面的 /Rotate**——
 * 和 `PdfRenderer` 渲染出来的位图同一个朝向，所以位图画多大，乘上去就是屏幕上的框。
 */
data class NRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun union(o: NRect) = NRect(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))
}

/**
 * 一页的文本层：[text] 的每个字符在 [boxes] 里有 4 个数（left, top, right, bottom）。
 * 词间空格和换行是 pdfbox 按版面推断出来的「分隔符」，没有字形，坐标是 NaN。
 */
class PageText internal constructor(val text: String, private val boxes: FloatArray) {
    init {
        require(boxes.size == text.length * 4) { "boxes/text size mismatch" }
    }

    val length: Int get() = text.length

    /** 每个字符所在的行号（以 `\n` 分隔符计）。 */
    private val lineOf: IntArray = IntArray(text.length).also { arr ->
        var line = 0
        for (i in text.indices) {
            arr[i] = line
            if (text[i] == '\n') line++
        }
    }

    fun hasGlyph(i: Int): Boolean = i in text.indices && !boxes[i * 4].isNaN()

    fun box(i: Int): NRect? =
        if (!hasGlyph(i)) null else NRect(boxes[i * 4], boxes[i * 4 + 1], boxes[i * 4 + 2], boxes[i * 4 + 3])

    fun line(i: Int): Int = lineOf[i]

    /**
     * 手指在 ([x], [y])（归一化坐标）处对应的字符下标；页面上没有任何字形时返回 -1。
     *
     * 1. 正好落在某个字形框里 → 就是它
     * 2. 否则在「竖直方向覆盖这个点（放宽 [slop]）」的那些字形里取水平最近的——手指按在行尾空白处，选中的是行尾那个字
     * 3. 再不行取框中心最近的字形
     */
    fun hitTest(x: Float, y: Float, slop: Float = 0.006f): Int {
        var best = -1
        var bestDx = Float.MAX_VALUE
        var nearest = -1
        var nearestD = Float.MAX_VALUE
        for (i in text.indices) {
            if (!hasGlyph(i)) continue
            val l = boxes[i * 4]
            val t = boxes[i * 4 + 1]
            val r = boxes[i * 4 + 2]
            val b = boxes[i * 4 + 3]
            if (x in l..r && y in t..b) return i
            if (y >= t - slop && y <= b + slop) {
                val dx = if (x < l) l - x else if (x > r) x - r else 0f
                if (dx < bestDx) {
                    bestDx = dx
                    best = i
                }
            }
            val cx = (l + r) / 2f - x
            val cy = (t + b) / 2f - y
            val d = cx * cx + cy * cy
            if (d < nearestD) {
                nearestD = d
                nearest = i
            }
        }
        return if (best >= 0) best else nearest
    }

    /**
     * 长按选词：拉丁字母 / 数字连成的一串算一个词；中日韩字符按单字（中文没有空格分词，
     * 选中一个字再拖动手柄扩展，比猜错词边界更好用）。返回 [start, end)。
     */
    fun wordAt(i: Int): IntRange {
        if (i !in text.indices) return IntRange.EMPTY
        val c = text[i]
        if (!isWordChar(c) || isCjk(c)) return i..i
        var s = i
        var e = i
        while (s > 0 && isWordChar(text[s - 1]) && !isCjk(text[s - 1])) s--
        while (e < text.length - 1 && isWordChar(text[e + 1]) && !isCjk(text[e + 1])) e++
        return s..e
    }

    /** [start, end) 范围（闭开）在页面上占的矩形：同一行里连续的字形合成一个框，跨行各自一框。 */
    fun rects(start: Int, end: Int): List<NRect> {
        val out = ArrayList<NRect>()
        var cur: NRect? = null
        var curLine = -1
        for (i in max(0, start) until min(end, text.length)) {
            val b = box(i) ?: continue
            val ln = lineOf[i]
            val c = cur
            cur = if (c != null && ln == curLine && sameRow(c, b)) c.union(b) else {
                if (c != null) out += c
                curLine = ln
                b
            }
        }
        cur?.let { out += it }
        return out
    }

    /** 选中的文字：分隔符保留成空格 / 换行，首尾空白去掉。 */
    fun slice(start: Int, end: Int): String = text.substring(max(0, start), min(end, text.length)).trim()

    /** 同一行（按 pdfbox 的行号）里排版跳了很远的两段（比如双栏）不合并，免得一个框横跨两栏。 */
    private fun sameRow(a: NRect, b: NRect): Boolean {
        val gap = b.left - a.right
        val h = max(a.height, b.height)
        return gap < h * 3f && abs(a.centerY - b.centerY) < h
    }

    companion object {
        val EMPTY = PageText("", FloatArray(0))

        fun isCjk(c: Char): Boolean = c in '\u3040'..'\u30FF' || c in '\u3400'..'\u4DBF' || c in '\u4E00'..'\u9FFF' ||
            c in '\uAC00'..'\uD7AF' || c in '\uF900'..'\uFAFF'

        private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\''
    }
}

/** 逐个字形地拼出 [PageText]。 */
class PageTextBuilder {
    private val sb = StringBuilder()
    private var boxes = FloatArray(256)

    /**
     * 一个字形可能对应多个字符（连字 "ﬁ" → "fi"、带附加符的字母）：按字符数把框横向等分，
     * 这样拖选到连字中间也能停在合理的位置。
     */
    fun glyph(unicode: String, rect: NRect) {
        if (unicode.isEmpty()) return
        val n = unicode.length
        val w = rect.width / n
        for (k in 0 until n) {
            append(unicode[k], rect.left + w * k, rect.top, rect.left + w * (k + 1), rect.bottom)
        }
    }

    /** 没有字形的分隔符（词间空格、换行）。连续的同类分隔符只留一个。 */
    fun separator(c: Char) {
        if (sb.isEmpty()) return
        val last = sb[sb.length - 1]
        if (last == c || last == '\n') return
        if (last == ' ' && c == '\n') {
            sb.setCharAt(sb.length - 1, '\n')
            return
        }
        append(c, Float.NaN, Float.NaN, Float.NaN, Float.NaN)
    }

    private fun append(c: Char, l: Float, t: Float, r: Float, b: Float) {
        val i = sb.length
        if ((i + 1) * 4 > boxes.size) boxes = boxes.copyOf(boxes.size * 2)
        sb.append(c)
        boxes[i * 4] = l
        boxes[i * 4 + 1] = t
        boxes[i * 4 + 2] = r
        boxes[i * 4 + 3] = b
    }

    fun build(): PageText {
        // 去掉末尾的分隔符
        var n = sb.length
        while (n > 0 && boxes[(n - 1) * 4].isNaN()) n--
        return PageText(sb.substring(0, n), boxes.copyOf(n * 4))
    }
}

/**
 * pdfbox 的字形坐标 → 归一化页面坐标。
 *
 * pdfbox 的 `TextPosition.getX()/getY()` 已经按页面 /Rotate 转到「显示坐标」（左上原点，y 是基线），
 * 并减去了 CropBox 的左下角；`getPageWidth()/getPageHeight()` 是**未旋转**的 CropBox 尺寸——
 * 所以页面转了 90°/270° 时，显示宽高要对调。
 *
 * 字形框的高度：pdfbox 给的 `getHeight()` 常常只有 x-height 那么高（选中框会显得「矮一截」），
 * 所以上沿取「字号 × 0.78」与它的较大者，下沿留字号的 0.22 给下伸部（g、p、y）。
 */
object GlyphGeometry {
    fun normalize(
        x: Float,
        baselineY: Float,
        width: Float,
        height: Float,
        fontSizePt: Float,
        pageWidth: Float,
        pageHeight: Float,
        rotation: Int,
    ): NRect {
        val rot = ((rotation % 360) + 360) % 360
        val dw = if (rot == 90 || rot == 270) pageHeight else pageWidth
        val dh = if (rot == 90 || rot == 270) pageWidth else pageHeight
        if (dw <= 0f || dh <= 0f) return NRect(0f, 0f, 0f, 0f)
        val size = abs(fontSizePt)
        val ascent = max(abs(height), size * 0.78f)
        val descent = size * 0.22f
        val w = max(abs(width), 0f)
        return NRect(
            (x / dw).coerceIn(0f, 1f),
            ((baselineY - ascent) / dh).coerceIn(0f, 1f),
            ((x + w) / dw).coerceIn(0f, 1f),
            ((baselineY + descent) / dh).coerceIn(0f, 1f),
        )
    }
}

/** 一段选区：同一页里的 [anchor]（起点，长按处）与 [focus]（拖动到的位置），都是字符下标。 */
data class TextSelection(val page: Int, val anchor: Int, val focus: Int) {
    val start: Int get() = min(anchor, focus)
    val endExclusive: Int get() = max(anchor, focus) + 1
}
