package com.ywr.farport.core.files.text

import com.ywr.farport.core.files.RandomReader
import java.io.Closeable

/** 屏幕上的一行。超长的物理行会被切成多段，后面的段 [continuation] 为 true、沿用同一个 [lineNumber]。 */
class TextSegment(val text: String, val lineNumber: Int, val continuation: Boolean)

/**
 * 大文本的分页视图：50 MB、上百万行的文件也只占几 MB 内存。
 *
 * 做法：
 * 1. [index] 顺序扫一遍文件，只记「每 [PAGE_SEGMENTS] 段的起始字节偏移 + 行号」（稀疏索引，每页 12 字节）；
 *    扫描是增量的，[segmentCount] 边扫边涨，界面可以先显示已扫到的部分
 * 2. [page] 按需读出一页对应的那段字节（≤ 约 260 KB）再解码，最近用过的页放 LRU
 * 3. 单行超过 [maxSegmentBytes]（比如 50 MB 的单行 JSON）在字符边界处硬切，避免一行就把内存吃光
 *
 * 线程：[index] 在一个后台线程跑一次；[page] 可在任意线程调用（阻塞 IO）。
 */
class TextDocument(
    private val reader: RandomReader,
    val encoding: TextEncoding,
    private val maxSegmentBytes: Int = 4096,
    private val cachedPages: Int = 24,
) : Closeable {

    val size: Long = reader.size
    private val start: Long = minOf(encoding.bomLength.toLong(), size)

    private val lock = Any()
    private var pageOffsets = LongArray(256)
    private var pageLines = IntArray(256) // 页首那一段的行号；负数表示它是上一行的续段
    private var pageCount = 0
    private var committedEnd = start

    /** 已经扫描出来的段数（界面上的行数）。 */
    @Volatile var segmentCount = 0
        private set

    /** 已扫到的物理行数。 */
    @Volatile var lineCount = 0
        private set

    @Volatile var scannedBytes = start
        private set

    @Volatile var indexComplete = false
        private set

    /** 最长一段的字节数（不换行模式下估算内容宽度用）。 */
    @Volatile var longestSegmentBytes = 0
        private set

    private val cache = object : LinkedHashMap<Int, List<TextSegment>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<TextSegment>>?) = size > cachedPages
    }

    /**
     * 扫描整个文件建立索引。阻塞，放后台线程；[cancelled] 返回 true 时尽快停下（索引停在已扫到的位置）。
     */
    fun index(cancelled: () -> Boolean = { false }) {
        if (indexComplete) return
        val scanner = SegmentScanner(encoding.kind, maxSegmentBytes)
        val buf = ByteArray(SCAN_BUFFER)
        var pos = start
        var segStart = start
        var lineNo = 1
        var continuation = false
        var segments = 0
        var longest = 0
        if (size > start) recordPage(start, 1, false)

        fun commit(absEnd: Long, newline: Boolean) {
            segments++
            val len = (absEnd - segStart).toInt()
            if (len > longest) longest = len
            segStart = absEnd
            val lineOfThis = lineNo
            if (newline) {
                lineNo++
                continuation = false
            } else {
                continuation = true
            }
            synchronized(lock) {
                committedEnd = absEnd
                if (segments % PAGE_SEGMENTS == 0) recordPage(absEnd, lineNo, continuation)
            }
            segmentCount = segments
            lineCount = lineOfThis
            longestSegmentBytes = longest
        }

        while (pos < size) {
            if (cancelled()) return
            val n = reader.readFully(pos, buf, 0, minOf(buf.size.toLong(), size - pos).toInt())
            if (n <= 0) break
            val base = pos
            scanner.feed(buf, 0, n) { end, newline -> commit(base + end, newline) }
            pos += n
            scannedBytes = pos
        }
        // 文件不以换行结尾：最后剩下的半行也是一段
        if (segStart < pos) commit(pos, newline = false)
        indexComplete = true
    }

    private fun recordPage(offset: Long, lineNo: Int, continuation: Boolean) = synchronized(lock) {
        if (pageCount == pageOffsets.size) {
            pageOffsets = pageOffsets.copyOf(pageCount * 2)
            pageLines = pageLines.copyOf(pageCount * 2)
        }
        pageOffsets[pageCount] = offset
        pageLines[pageCount] = if (continuation) -lineNo else lineNo
        pageCount++
    }

    /** 第 [index] 页的段（每页 [PAGE_SEGMENTS] 段，最后一页可能不满）。阻塞 IO。 */
    fun page(index: Int): List<TextSegment> {
        synchronized(cache) { cache[index] }?.let { return it }
        val from: Long
        val to: Long
        val firstLine: Int
        val expected: Int
        val complete: Boolean
        synchronized(lock) {
            if (index < 0 || index >= pageCount) return emptyList()
            from = pageOffsets[index]
            to = if (index + 1 < pageCount) pageOffsets[index + 1] else committedEnd
            firstLine = pageLines[index]
            expected = minOf(PAGE_SEGMENTS, segmentCount - index * PAGE_SEGMENTS)
            complete = index + 1 < pageCount || indexComplete
        }
        if (expected <= 0 || to <= from) return emptyList()
        val bytes = ByteArray((to - from).toInt())
        val got = reader.readFully(from, bytes, 0, bytes.size)

        val out = ArrayList<TextSegment>(expected)
        var lineNo = if (firstLine < 0) -firstLine else firstLine
        var continuation = firstLine < 0
        var segStart = 0
        val scanner = SegmentScanner(encoding.kind, maxSegmentBytes)
        fun emit(end: Int, newline: Boolean) {
            if (out.size >= expected) return
            out += TextSegment(decode(bytes, segStart, end), lineNo, continuation)
            segStart = end
            if (newline) {
                lineNo++
                continuation = false
            } else {
                continuation = true
            }
        }
        scanner.feed(bytes, 0, got, ::emit)
        if (segStart < got) emit(got, newline = false)
        if (complete && out.size == expected) synchronized(cache) { cache[index] = out }
        return out
    }

    private fun decode(bytes: ByteArray, from: Int, to: Int): String {
        var s = String(bytes, from, to - from, encoding.charset)
        if (s.endsWith('\n')) s = s.substring(0, s.length - 1)
        if (s.endsWith('\r')) s = s.substring(0, s.length - 1)
        return s
    }

    /** 第 [line] 行（从 1 起）的第一段在第几段；行号超出已扫描范围时返回最后一段。 */
    fun segmentIndexOfLine(line: Int): Int {
        val target = line.coerceAtLeast(1)
        val p: Int
        synchronized(lock) {
            if (pageCount == 0) return 0
            // 找最后一个「页首行号 ≤ target」的页
            var lo = 0
            var hi = pageCount - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (kotlin.math.abs(pageLines[mid]) <= target) lo = mid else hi = mid - 1
            }
            p = lo
        }
        var pageIndex = p
        // 页首是续段且行号恰好等于目标：这一行的开头在更前面的页里
        while (pageIndex > 0) {
            val head = synchronized(lock) { pageLines[pageIndex] }
            if (head < 0 && -head == target) pageIndex-- else break
        }
        val segs = page(pageIndex)
        val i = segs.indexOfFirst { it.lineNumber == target && !it.continuation }
        val inPage = if (i >= 0) i else (segs.size - 1).coerceAtLeast(0)
        return (pageIndex * PAGE_SEGMENTS + inPage).coerceAtMost((segmentCount - 1).coerceAtLeast(0))
    }

    /**
     * 文件开头的文字，最多 [maxChars] 个字符（给「复制全文」用）：按页读，被硬切的长行接回去，行与行之间是 `\n`。
     * 返回文字，以及它是不是整篇（没被 [maxChars] 截断、索引也建完了）。阻塞 IO。
     */
    fun head(maxChars: Int): Pair<String, Boolean> {
        val sb = StringBuilder()
        val pages = synchronized(lock) { pageCount }
        var first = true
        for (p in 0 until pages) {
            for (seg in page(p)) {
                if (!first && !seg.continuation) sb.append('\n')
                first = false
                sb.append(seg.text)
                if (sb.length > maxChars) {
                    // 不把代理对切成两半
                    val end = if (Character.isHighSurrogate(sb[maxChars - 1])) maxChars - 1 else maxChars
                    return sb.substring(0, end) to false
                }
            }
        }
        return sb.toString() to indexComplete
    }

    override fun close() = reader.close()

    companion object {
        const val PAGE_SEGMENTS = 64
        private const val SCAN_BUFFER = 256 * 1024
    }
}

/**
 * 顺序喂字节、吐出「段」的结束位置。索引和分页解码用的是同一个扫描器，保证两边切出来的段完全一致。
 *
 * 换行只认 LF（CRLF 的 CR 在解码时去掉）。超过 [max] 字节的行在字符边界处切开：
 * UTF-8 看续字节，GBK/GB18030 跟踪双/四字节状态，UTF-16 按 2 字节单元且不拆代理对。
 * 遇到非法字节序列找不到边界时，再多等 [SLACK] 字节就强行切，保证单段大小有上界。
 */
internal class SegmentScanner(private val kind: TextEncoding.Kind, private val max: Int) {
    private var segLen = 0
    private var gbkState = 0
    private var half = false
    private var first = 0
    private var prevHighSurrogate = false

    inline fun feed(buf: ByteArray, from: Int, to: Int, onEnd: (endExclusive: Int, newline: Boolean) -> Unit) {
        when (kind) {
            TextEncoding.Kind.Utf16Le, TextEncoding.Kind.Utf16Be -> {
                val le = kind == TextEncoding.Kind.Utf16Le
                for (i in from until to) {
                    val b = buf[i].toInt() and 0xff
                    if (!half) {
                        first = b
                        half = true
                        continue
                    }
                    half = false
                    val unit = if (le) (b shl 8) or first else (first shl 8) or b
                    if (unit == 0x000A) {
                        onEnd(i + 1, true)
                        segLen = 0
                        prevHighSurrogate = false
                        continue
                    }
                    // 满了就在这个单元**之前**切开（i - 1 是它的第一个字节；跨缓冲区时可能是 from - 1，
                    // 调用方按绝对偏移换算即可）。不拆代理对；不在 CR 前切（免得 CRLF 单独成一段）。
                    if (segLen >= max && ((!prevHighSurrogate && unit != 0x000D) || segLen >= max + SLACK)) {
                        onEnd(i - 1, false)
                        segLen = 0
                    }
                    segLen += 2
                    prevHighSurrogate = unit in 0xD800..0xDBFF
                }
            }
            else -> {
                val utf8 = kind == TextEncoding.Kind.Utf8
                val gbk = kind == TextEncoding.Kind.Gbk
                for (i in from until to) {
                    val b = buf[i].toInt() and 0xff
                    if (b == 0x0A) {
                        onEnd(i + 1, true)
                        segLen = 0
                        gbkState = 0
                        continue
                    }
                    if (segLen >= max) {
                        // 在字符边界处切；不在 CR 前切（免得恰好满 max 的行后面的 CRLF 单独成一段）
                        val boundary = b != 0x0D && when {
                            utf8 -> b and 0xC0 != 0x80
                            gbk -> gbkState == 0
                            else -> true
                        }
                        if (boundary || segLen >= max + SLACK) {
                            onEnd(i, false)
                            segLen = 0
                            gbkState = 0
                        }
                    }
                    segLen++
                    if (gbk) {
                        gbkState = when (gbkState) {
                            0 -> if (b in 0x81..0xFE) 1 else 0
                            1 -> if (b in 0x30..0x39) 2 else 0
                            2 -> 3
                            else -> 0
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val SLACK = 8
    }
}
