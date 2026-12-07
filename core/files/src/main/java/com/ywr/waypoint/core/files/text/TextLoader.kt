package com.ywr.waypoint.core.files.text

import com.ywr.waypoint.core.files.RandomReader

/** 小文件（Markdown、HTML、压缩包里的说明）整篇读成字符串；超过上限只读开头。 */
object TextLoader {
    class Loaded(val text: String, val encoding: TextEncoding, val truncated: Boolean)

    fun load(reader: RandomReader, maxBytes: Int): Loaded {
        val want = minOf(reader.size, maxBytes.toLong()).toInt()
        val bytes = ByteArray(want)
        val got = reader.readFully(0, bytes, 0, want)
        val truncated = reader.size > got
        val enc = EncodingDetector.detect(bytes, minOf(got, EncodingDetector.SAMPLE_BYTES), atEof = !truncated && got <= EncodingDetector.SAMPLE_BYTES)
        val from = minOf(enc.bomLength, got)
        return Loaded(String(bytes, from, got - from, enc.charset), enc, truncated)
    }

    /** 读文件开头的一段样本用于编码检测 / 文本嗅探。返回 (样本, 是否已到文件尾)。 */
    fun sample(reader: RandomReader, maxBytes: Int = EncodingDetector.SAMPLE_BYTES): Pair<ByteArray, Boolean> {
        val want = minOf(reader.size, maxBytes.toLong()).toInt()
        val bytes = ByteArray(want)
        val got = reader.readFully(0, bytes, 0, want)
        return (if (got == want) bytes else bytes.copyOf(got)) to (reader.size <= got)
    }
}
