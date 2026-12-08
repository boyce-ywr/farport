package com.ywr.waypoint.core.files.text

import java.nio.charset.Charset

/** 文本预览支持的编码。[kind] 决定按什么规则找行尾、在哪里可以安全地断开。 */
class TextEncoding(val label: String, val charset: Charset, val kind: Kind, val bomLength: Int = 0) {
    enum class Kind { Utf8, Utf16Le, Utf16Be, Gbk, SingleByte }

    override fun toString(): String = label

    companion object {
        val Utf8 = TextEncoding("UTF-8", Charsets.UTF_8, Kind.Utf8)
        val Utf8Bom = TextEncoding("UTF-8 (BOM)", Charsets.UTF_8, Kind.Utf8, 3)
        val Utf16Le = TextEncoding("UTF-16 LE", Charsets.UTF_16LE, Kind.Utf16Le)
        val Utf16LeBom = TextEncoding("UTF-16 LE (BOM)", Charsets.UTF_16LE, Kind.Utf16Le, 2)
        val Utf16Be = TextEncoding("UTF-16 BE", Charsets.UTF_16BE, Kind.Utf16Be)
        val Utf16BeBom = TextEncoding("UTF-16 BE (BOM)", Charsets.UTF_16BE, Kind.Utf16Be, 2)

        /** 用 GB18030 解码：它是 GBK 的超集，GBK 文件解出来完全一样，还能多认四字节扩展区。 */
        val Gbk = TextEncoding("GBK", Charset.forName("GB18030"), Kind.Gbk)
        val Latin1 = TextEncoding("Latin-1", Charsets.ISO_8859_1, Kind.SingleByte)

        /** 给用户手动切换用的列表（不带 BOM 的变体；BOM 由检测结果决定）。 */
        val choices: List<TextEncoding> = listOf(Utf8, Gbk, Utf16Le, Utf16Be, Latin1)
    }
}

/**
 * 编码检测：BOM → UTF-8 合法性 → 无 BOM 的 UTF-16（看 NUL 落在奇偶哪一边）→ GBK 合法性 → 兜底 Latin-1。
 * 只看文件开头的一段样本，所以 [atEof] 为 false 时允许样本末尾有一个被截断的多字节字符。
 */
object EncodingDetector {
    const val SAMPLE_BYTES = 256 * 1024

    fun detect(sample: ByteArray, length: Int = sample.size, atEof: Boolean = true): TextEncoding {
        if (length >= 3 && u(sample, 0) == 0xEF && u(sample, 1) == 0xBB && u(sample, 2) == 0xBF) return TextEncoding.Utf8Bom
        if (length >= 2) {
            if (u(sample, 0) == 0xFF && u(sample, 1) == 0xFE) return TextEncoding.Utf16LeBom
            if (u(sample, 0) == 0xFE && u(sample, 1) == 0xFF) return TextEncoding.Utf16BeBom
        }
        utf16WithoutBom(sample, length)?.let { return it }
        if (isValidUtf8(sample, length, atEof)) return TextEncoding.Utf8
        if (isValidGbk(sample, length, atEof)) return TextEncoding.Gbk
        return TextEncoding.Latin1
    }

    private fun u(b: ByteArray, i: Int) = b[i].toInt() and 0xff

    /**
     * 没有 BOM 的 UTF-16：西文/代码为主的文本里，每个字符的高字节是 0，
     * 所以 NUL 会大量集中在奇数位（LE）或偶数位（BE），另一边几乎没有。
     */
    private fun utf16WithoutBom(b: ByteArray, length: Int): TextEncoding? {
        if (length < 4) return null
        val n = length and 1.inv()
        var evenZero = 0
        var oddZero = 0
        var i = 0
        while (i < n) {
            if (b[i].toInt() == 0) evenZero++
            if (b[i + 1].toInt() == 0) oddZero++
            i += 2
        }
        val units = n / 2
        return when {
            oddZero * 10 >= units * 4 && evenZero * 50 <= units -> TextEncoding.Utf16Le
            evenZero * 10 >= units * 4 && oddZero * 50 <= units -> TextEncoding.Utf16Be
            else -> null
        }
    }

    /** 严格的 UTF-8 校验：拒绝过长编码、代理区、超过 U+10FFFF；不允许 NUL（那多半是二进制）。 */
    fun isValidUtf8(b: ByteArray, length: Int = b.size, atEof: Boolean = true): Boolean {
        var i = 0
        while (i < length) {
            val c = u(b, i)
            val need: Int
            val min: Int
            when {
                c == 0 -> return false
                c < 0x80 -> {
                    i++
                    continue
                }
                c in 0xC2..0xDF -> { need = 1; min = 0x80 }
                c in 0xE0..0xEF -> { need = 2; min = 0x800 }
                c in 0xF0..0xF4 -> { need = 3; min = 0x10000 }
                else -> return false
            }
            if (i + need >= length) {
                // 样本在一个字符中间断开：已有的续字节必须合法，且不是真正的文件尾
                if (atEof) return false
                for (k in i + 1 until length) if (u(b, k) and 0xC0 != 0x80) return false
                return true
            }
            var cp = c and (0xFF shr (need + 2))
            for (k in 1..need) {
                val t = u(b, i + k)
                if (t and 0xC0 != 0x80) return false
                cp = (cp shl 6) or (t and 0x3F)
            }
            if (cp < min || cp > 0x10FFFF || cp in 0xD800..0xDFFF) return false
            i += need + 1
        }
        return true
    }

    /**
     * GBK / GB18030 的字节结构校验：单字节 < 0x80；双字节 首 0x81–0xFE、尾 0x40–0xFE（除 0x7F）；
     * 四字节 首 0x81–0xFE、二 0x30–0x39、三 0x81–0xFE、四 0x30–0x39。至少要有一个多字节字符才算。
     */
    fun isValidGbk(b: ByteArray, length: Int = b.size, atEof: Boolean = true): Boolean {
        var i = 0
        var multi = 0
        while (i < length) {
            val c = u(b, i)
            when {
                c == 0 -> return false
                c < 0x80 -> i++
                c == 0x80 || c == 0xFF -> return false
                else -> {
                    if (i + 1 >= length) return !atEof && multi > 0
                    val t = u(b, i + 1)
                    if (t in 0x30..0x39) {
                        if (i + 3 >= length) return !atEof && multi > 0
                        if (u(b, i + 2) !in 0x81..0xFE || u(b, i + 3) !in 0x30..0x39) return false
                        i += 4
                    } else {
                        if (t < 0x40 || t == 0x7F || t == 0xFF) return false
                        i += 2
                    }
                    multi++
                }
            }
        }
        return multi > 0
    }
}
