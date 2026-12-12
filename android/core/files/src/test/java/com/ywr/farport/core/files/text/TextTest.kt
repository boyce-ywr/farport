package com.ywr.farport.core.files.text

import com.ywr.farport.core.files.RandomReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset

private class BytesReader(private val data: ByteArray, private val chunk: Int = Int.MAX_VALUE) : RandomReader {
    var reads = 0
    var bytesRead = 0L
    override val size: Long get() = data.size.toLong()
    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= data.size) return -1
        // chunk 用来模拟 SFTP 那样「一次只给一小块」的后端
        val n = minOf(length, chunk, data.size - position.toInt())
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        reads++
        bytesRead += n
        return n
    }
    override fun close() {}
}

private val GBK: Charset = Charset.forName("GBK")

class EncodingDetectorTest {
    private fun detect(b: ByteArray, atEof: Boolean = true) = EncodingDetector.detect(b, b.size, atEof)

    @Test fun boms() {
        assertSame(TextEncoding.Utf8Bom, detect(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hi".toByteArray()))
        assertSame(TextEncoding.Utf16LeBom, detect(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hi".toByteArray(Charsets.UTF_16LE)))
        assertSame(TextEncoding.Utf16BeBom, detect(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "hi".toByteArray(Charsets.UTF_16BE)))
        assertEquals(3, TextEncoding.Utf8Bom.bomLength)
        assertEquals(2, TextEncoding.Utf16LeBom.bomLength)
    }

    @Test fun asciiAndUtf8() {
        assertSame(TextEncoding.Utf8, detect("plain ascii\n".toByteArray()))
        assertSame(TextEncoding.Utf8, detect(ByteArray(0)))
        assertSame(TextEncoding.Utf8, detect("中文、emoji 😀、ñ\n".toByteArray()))
    }

    @Test fun gbk() {
        assertSame(TextEncoding.Gbk, detect("这是一段 GBK 编码的中文文本，包含标点。\r\n第二行".toByteArray(GBK)))
        // GB18030 四字节区（GBK 之外的字）
        assertSame(TextEncoding.Gbk, detect("扩展字：\uD840\uDC00 结束".toByteArray(Charset.forName("GB18030"))))
        assertEquals("汉字", String("汉字".toByteArray(GBK), TextEncoding.Gbk.charset))
    }

    @Test fun utf16WithoutBom() {
        assertSame(TextEncoding.Utf16Le, detect("fun main() { println(1) }\n".toByteArray(Charsets.UTF_16LE)))
        assertSame(TextEncoding.Utf16Be, detect("fun main() { println(1) }\n".toByteArray(Charsets.UTF_16BE)))
    }

    @Test fun fallsBackToLatin1() {
        // 0xFF 在 UTF-8 和 GBK 里都不合法
        assertSame(TextEncoding.Latin1, detect(byteArrayOf('a'.code.toByte(), 0xFF.toByte(), 'b'.code.toByte())))
        // 单个 0xE9（Latin-1 的 é）后面跟 ASCII：不是合法 UTF-8；GBK 里 E9 20 也不合法
        assertSame(TextEncoding.Latin1, detect(byteArrayOf('c'.code.toByte(), 0xE9.toByte(), ' '.code.toByte())))
    }

    @Test fun strictUtf8Validation() {
        fun valid(vararg b: Int) = EncodingDetector.isValidUtf8(ByteArray(b.size) { b[it].toByte() })
        assertTrue(valid(0xE4, 0xB8, 0xAD))
        assertFalse("过长编码", valid(0xC0, 0x80))
        assertFalse("过长编码", valid(0xE0, 0x80, 0x80))
        assertFalse("代理区", valid(0xED, 0xA0, 0x80))
        assertFalse("超出 U+10FFFF", valid(0xF4, 0x90, 0x80, 0x80))
        assertFalse("孤立续字节", valid(0x80))
        assertFalse("NUL 当作二进制", valid(0x61, 0x00))
        assertFalse("文件尾截断", valid(0xE4, 0xB8))
    }

    @Test fun sampleCutInTheMiddleOfACharacter() {
        val utf8 = "汉字汉字".toByteArray()
        assertSame("样本不是文件尾：允许末尾半个字符", TextEncoding.Utf8, detect(utf8.copyOf(utf8.size - 1), atEof = false))
        assertTrue(detect(utf8.copyOf(utf8.size - 1), atEof = true) !== TextEncoding.Utf8)
        val gbk = "汉字汉字".toByteArray(GBK)
        assertSame(TextEncoding.Gbk, detect(gbk.copyOf(gbk.size - 1), atEof = false))
    }

    @Test fun utf8TakesPrecedenceOverGbk() {
        // 合法 UTF-8 的中文在字节结构上往往也是「合法 GBK」，必须先判 UTF-8
        val b = "中文".toByteArray()
        assertTrue(EncodingDetector.isValidGbk(b))
        assertSame(TextEncoding.Utf8, detect(b))
    }
}

class TextDocumentTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun doc(bytes: ByteArray, enc: TextEncoding = EncodingDetector.detect(bytes), max: Int = 4096, chunk: Int = Int.MAX_VALUE) =
        TextDocument(BytesReader(bytes, chunk), enc, max).also { it.index() }

    private fun TextDocument.all(): List<TextSegment> =
        (0..(segmentCount - 1) / TextDocument.PAGE_SEGMENTS).flatMap { page(it) }.take(segmentCount)

    @Test fun emptyFile() {
        val d = doc(ByteArray(0))
        assertEquals(0, d.segmentCount)
        assertTrue(d.indexComplete)
        assertTrue(d.page(0).isEmpty())
        assertEquals(0, d.segmentIndexOfLine(5))
    }

    @Test fun linesWithAndWithoutTrailingNewline() {
        assertEquals(listOf("a", "b", "c"), doc("a\nb\nc\n".toByteArray()).all().map { it.text })
        val d = doc("a\nb\nc".toByteArray())
        assertEquals(listOf("a", "b", "c"), d.all().map { it.text })
        assertEquals(listOf(1, 2, 3), d.all().map { it.lineNumber })
        assertEquals(3, d.lineCount)
        assertEquals(listOf("", "", "x"), doc("\n\nx".toByteArray()).all().map { it.text })
        assertEquals(listOf("only"), doc("only".toByteArray()).all().map { it.text })
        assertEquals(listOf(""), doc("\n".toByteArray()).all().map { it.text })
    }

    @Test fun headJoinsLinesBackIncludingHardSplitOnes() {
        // 跨页（> 64 段）、空行、被硬切成几段的长行：拼回来和原文一样（结尾的换行不算）
        val long = "x".repeat(10_000)
        val text = (1..200).joinToString("\n") { "line $it" } + "\n\n" + long + "\n中文 last"
        val d = doc(text.toByteArray(), max = 4096)
        assertTrue(d.segmentCount > 200 + 3)
        assertEquals(text to true, d.head(1_000_000))
        assertEquals("" to true, doc(ByteArray(0)).head(100))
        assertEquals("\nx" to true, doc("\n\nx".toByteArray()).head(100).let { it.first.removePrefix("\n") to it.second })
        assertEquals("a\nb" to true, doc("a\r\nb\r\n".toByteArray()).head(100))
    }

    @Test fun headStopsAtTheLimitAndSaysSo() {
        val text = (1..5000).joinToString("\n") { "row $it" }
        val (out, whole) = doc(text.toByteArray()).head(1000)
        assertFalse(whole)
        assertEquals(text.substring(0, 1000), out)
        // 切点落在 emoji 中间：往前让一个字符
        val (e, w) = doc(("ab" + "😀".repeat(50)).toByteArray()).head(5)
        assertFalse(w)
        assertEquals("ab😀", e)
        // 索引没扫完（被取消）：给出已扫到的部分，但不说是整篇
        val partial = TextDocument(BytesReader(text.toByteArray()), TextEncoding.Utf8)
        partial.index(cancelled = { true })
        assertFalse(partial.head(1_000_000).second)
    }

    @Test fun crlfIsStripped() {
        val d = doc("one\r\ntwo\r\n\r\nthree".toByteArray())
        assertEquals(listOf("one", "two", "", "three"), d.all().map { it.text })
    }

    @Test fun bomIsSkipped() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "first\nsecond\n".toByteArray()
        assertEquals(listOf("first", "second"), doc(bytes).all().map { it.text })
        val onlyBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(0, doc(onlyBom).segmentCount)
    }

    @Test fun manyLinesSpanPagesWithCorrectNumbers() {
        val n = 1000
        val text = (1..n).joinToString("\n") { "line $it" } + "\n"
        val d = doc(text.toByteArray())
        assertEquals(n, d.segmentCount)
        assertEquals(n, d.lineCount)
        val all = d.all()
        for (i in 0 until n) {
            assertEquals("line ${i + 1}", all[i].text)
            assertEquals(i + 1, all[i].lineNumber)
            assertFalse(all[i].continuation)
        }
        // 随机访问中间某页
        val p7 = d.page(7)
        assertEquals(TextDocument.PAGE_SEGMENTS, p7.size)
        assertEquals("line ${7 * 64 + 1}", p7.first().text)
        assertEquals(1000 % 64, d.page(15).size)
        assertTrue(d.page(16).isEmpty())
        assertTrue(d.page(-1).isEmpty())
    }

    @Test fun exactlyOnePage() {
        val d = doc((1..64).joinToString("") { "$it\n" }.toByteArray())
        assertEquals(64, d.segmentCount)
        assertEquals(64, d.page(0).size)
        assertTrue(d.page(1).isEmpty())
    }

    @Test fun longLineIsSplitAtCharacterBoundariesUtf8() {
        // 3 字节一个的汉字，max 不是 3 的倍数：硬切点必须落在字符边界上
        val line = "汉".repeat(1000)
        val d = doc("before\n$line\nafter\n".toByteArray(), max = 100)
        val all = d.all()
        assertEquals("before", all.first().text)
        assertEquals("after", all.last().text)
        val mid = all.subList(1, all.size - 1)
        assertTrue("长行被切成多段", mid.size >= 30)
        assertEquals("拼回去一字不差、没有替换符", line, mid.joinToString("") { it.text })
        assertFalse(mid.any { '\uFFFD' in it.text })
        assertTrue(mid.all { it.lineNumber == 2 })
        assertFalse(mid.first().continuation)
        assertTrue(mid.drop(1).all { it.continuation })
        assertEquals(3, all.last().lineNumber)
        assertTrue(d.longestSegmentBytes <= 100 + 8)
    }

    @Test fun longLineSplitGbkAndGb18030() {
        val line = "中文a".repeat(700) + "\uD840\uDC00".repeat(50) // 末尾是四字节字符
        val bytes = "$line\nend".toByteArray(Charset.forName("GB18030"))
        val d = doc(bytes, TextEncoding.Gbk, max = 97)
        val all = d.all()
        assertEquals(line, all.dropLast(1).joinToString("") { it.text })
        assertEquals("end", all.last().text)
        assertEquals(2, all.last().lineNumber)
    }

    @Test fun utf16LinesAndSurrogatePairs() {
        val text = "first 行\r\n" + "😀".repeat(300) + "\nlast"
        for (enc in listOf(TextEncoding.Utf16Le, TextEncoding.Utf16Be)) {
            val d = doc(text.toByteArray(enc.charset), enc, max = 50)
            val all = d.all()
            assertEquals("first 行", all.first().text)
            assertEquals("last", all.last().text)
            assertEquals("代理对不被拆开", "😀".repeat(300), all.subList(1, all.size - 1).joinToString("") { it.text })
            assertEquals(3, all.last().lineNumber)
        }
        // 带 BOM
        val withBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "a\nb\n".toByteArray(Charsets.UTF_16LE)
        assertEquals(listOf("a", "b"), doc(withBom).all().map { it.text })
    }

    @Test fun lineOfExactlyMaxBytesDoesNotLeaveAnEmptyTail() {
        for (eol in listOf("\n", "\r\n")) {
            val d = doc(("a".repeat(100) + eol + "b".repeat(200) + eol + "c").toByteArray(), max = 100)
            assertEquals(listOf("a".repeat(100), "b".repeat(100), "b".repeat(100), "c"), d.all().map { it.text })
            assertEquals(listOf(1, 2, 2, 3), d.all().map { it.lineNumber })
        }
        val u = doc(("a".repeat(50) + "\r\n" + "b").toByteArray(Charsets.UTF_16LE), TextEncoding.Utf16Le, max = 100)
        assertEquals(listOf("a".repeat(50), "b"), u.all().map { it.text })
    }

    @Test fun utf16UnitSplitAcrossReadBuffers() {
        // 每次只给 3 字节：2 字节的单元会被读缓冲区从中间劈开
        val text = (1..300).joinToString("\n") { "行$it " + "长".repeat(40) }
        val d = doc(text.toByteArray(Charsets.UTF_16BE), TextEncoding.Utf16Be, max = 32, chunk = 3)
        assertEquals(text, d.all().joinToString("") { (if (it.continuation || it.lineNumber == 1) "" else "\n") + it.text })
        assertEquals(300, d.lineCount)
    }

    @Test fun singleHugeLineStaysBounded() {
        // 2 MB 没有任何换行（比如压缩过的 JSON）
        val bytes = ByteArray(2 * 1024 * 1024) { ('a' + it % 26).code.toByte() }
        val d = doc(bytes)
        assertEquals(512, d.segmentCount)
        assertEquals(1, d.lineCount)
        assertEquals(4096, d.page(3).first().text.length)
        assertTrue(d.page(1).first().continuation)
        assertEquals(bytes.size.toLong(), d.all().sumOf { it.text.length.toLong() })
    }

    @Test fun invalidBytesNeverProduceUnboundedSegments() {
        // 全是 UTF-8 续字节：找不到字符边界也必须切
        val d = doc(ByteArray(100_000) { 0x80.toByte() }, TextEncoding.Utf8, max = 1000)
        assertTrue(d.longestSegmentBytes <= 1008)
        assertTrue(d.segmentCount >= 99)
    }

    @Test fun backendThatReturnsShortReads() {
        val text = (1..5000).joinToString("\n") { "行 $it 的内容" }
        val d = doc(text.toByteArray(), chunk = 777)
        assertEquals(5000, d.segmentCount)
        assertEquals("行 4321 的内容", d.page(4320 / 64)[4320 % 64].text)
    }

    @Test fun segmentIndexOfLine() {
        val text = (1..500).joinToString("\n") { if (it == 200) "x".repeat(1000) else "l$it" }
        val d = doc(text.toByteArray(), max = 100)
        assertEquals(0, d.segmentIndexOfLine(1))
        assertEquals(0, d.segmentIndexOfLine(-3))
        assertEquals(198, d.segmentIndexOfLine(199))
        val i200 = d.segmentIndexOfLine(200)
        assertEquals(199, i200)
        // 第 200 行占 10 段，之后的行号都往后推 9
        val i201 = d.segmentIndexOfLine(201)
        assertEquals(209, i201)
        assertEquals("l201", d.page(i201 / 64)[i201 % 64].text)
        val i450 = d.segmentIndexOfLine(450)
        assertEquals("l450", d.page(i450 / 64)[i450 % 64].text)
        assertEquals("超出范围落在最后一段", d.segmentCount - 1, d.segmentIndexOfLine(99_999))
    }

    @Test fun cancelledIndexKeepsWhatWasScanned() {
        val bytes = (1..200_000).joinToString("\n") { "row $it" }.toByteArray()
        val d = TextDocument(BytesReader(bytes), TextEncoding.Utf8)
        var calls = 0
        d.index(cancelled = { ++calls > 2 })
        assertFalse(d.indexComplete)
        assertTrue(d.segmentCount in 1 until 200_000)
        // 已扫到的部分可以正常读
        assertEquals("row 1", d.page(0).first().text)
        val last = d.segmentCount - 1
        assertEquals("row ${last + 1}", d.page(last / 64)[last % 64].text)
    }

    @Test fun pagesAreCachedAndCacheIsBounded() {
        val bytes = (1..64 * 100).joinToString("\n") { "r$it" }.toByteArray()
        val reader = BytesReader(bytes)
        val d = TextDocument(reader, TextEncoding.Utf8, cachedPages = 4).also { it.index() }
        reader.reads = 0
        d.page(10); d.page(10); d.page(10)
        assertEquals("同一页只读一次盘", 1, reader.reads)
        for (p in 20..40) d.page(p)
        reader.reads = 0
        d.page(10)
        assertEquals("被 LRU 淘汰后重新读", 1, reader.reads)
    }

    /**
     * D10：50 MB 文本预览不 OOM。这里用一个真实的 50 MB 文件验证：
     * 建索引 + 跳读头/中/尾三处，JVM 堆增量远小于文件大小，读盘量也只是「一遍顺序扫描 + 几页」。
     */
    @Test fun fiftyMegabyteFileStaysSmallInMemory() {
        val f = tmp.newFile("50mb.log")
        val line = "2026-12-07 12:00:00.000 INFO  [worker-7] 处理请求 /api/v1/items?id=%07d 耗时 12ms\n"
        var lines = 0
        f.outputStream().buffered(1 shl 20).use { out ->
            var written = 0L
            while (written < 50L * 1024 * 1024) {
                val b = line.format(lines).toByteArray()
                out.write(b)
                written += b.size
                lines++
            }
        }
        val raf = RandomAccessFile(f, "r")
        var bytesRead = 0L
        val reader = object : RandomReader {
            override val size = raf.length()
            override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
                val n = raf.channel.read(ByteBuffer.wrap(buffer, offset, length), position)
                if (n > 0) bytesRead += n
                return n
            }
            override fun close() = raf.close()
        }
        val rt = Runtime.getRuntime()
        System.gc()
        val before = rt.totalMemory() - rt.freeMemory()
        val t0 = System.nanoTime()
        val d = TextDocument(reader, TextEncoding.Utf8)
        d.index()
        val indexMs = (System.nanoTime() - t0) / 1_000_000
        assertEquals(lines, d.segmentCount)
        assertEquals(lines, d.lineCount)

        val head = d.page(0).first()
        val midIndex = lines / 2
        val mid = d.page(midIndex / 64)[midIndex % 64]
        val tailIndex = lines - 1
        val tail = d.page(tailIndex / 64)[tailIndex % 64]
        assertTrue(head.text.endsWith("id=0000000 耗时 12ms"))
        assertTrue(mid.text.contains("id=%07d".format(midIndex)))
        assertEquals(midIndex + 1, mid.lineNumber)
        assertTrue(tail.text.contains("id=%07d".format(tailIndex)))
        for (p in 0 until 200) d.page(p * 31 % (lines / 64)) // 模拟来回滚动

        System.gc()
        val after = rt.totalMemory() - rt.freeMemory()
        val growthMb = (after - before) / (1024.0 * 1024.0)
        println("50 MB / $lines 行：建索引 $indexMs ms，堆增量 %.1f MB，读盘 %.1f MB".format(growthMb, bytesRead / 1048576.0))
        assertTrue("堆增量 %.1f MB 应远小于 50 MB".format(growthMb), growthMb < 16)
        assertTrue("读盘量应约等于一遍扫描", bytesRead < 50L * 1024 * 1024 + 80L * 1024 * 1024)
        d.close()
    }
}

class TextLoaderTest {
    @Test fun loadsWholeSmallFileAndDetectsEncoding() {
        val r = TextLoader.load(BytesReader("# 标题\n正文".toByteArray(GBK)), 1 shl 20)
        assertEquals("# 标题\n正文", r.text)
        assertSame(TextEncoding.Gbk, r.encoding)
        assertFalse(r.truncated)
    }

    @Test fun truncatesAtLimitAndStripsBom() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abcdefghij".toByteArray()
        val r = TextLoader.load(BytesReader(bytes), 8)
        assertEquals("abcde", r.text)
        assertTrue(r.truncated)
        val (sample, eof) = TextLoader.sample(BytesReader(bytes), 4)
        assertEquals(4, sample.size)
        assertFalse(eof)
        assertTrue(TextLoader.sample(BytesReader(bytes)).second)
    }
}
