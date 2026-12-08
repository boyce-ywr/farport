package com.ywr.waypoint.core.vnc

import com.ywr.waypoint.core.base.tx
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** RFB 编码号（RFC 6143 §7.7 + 社区扩展）。 */
object Encoding {
    const val RAW = 0
    const val COPY_RECT = 1
    const val RRE = 2
    const val HEXTILE = 5
    const val TIGHT = 7
    const val ZRLE = 16

    /** Tight 的 PNG 变体：子编码 0x0A 是 PNG，其余同 Tight。 */
    const val TIGHT_PNG = -260

    const val DESKTOP_SIZE = -223
    const val LAST_RECT = -224
    const val CURSOR = -239
    const val EXTENDED_DESKTOP_SIZE = -308

    /** Tight JPEG 质量 0..9：-32 + q。 */
    const val JPEG_QUALITY_0 = -32

    /** zlib 压缩级别 0..9：-256 + level。 */
    const val COMPRESS_LEVEL_0 = -256

    fun name(e: Int): String = when (e) {
        RAW -> "Raw"
        COPY_RECT -> "CopyRect"
        RRE -> "RRE"
        HEXTILE -> "Hextile"
        TIGHT -> "Tight"
        ZRLE -> "ZRLE"
        TIGHT_PNG -> "TightPNG"
        else -> "#$e"
    }
}

/**
 * Tight 的 JPEG / PNG 子编码由平台解码（Android 上是 BitmapFactory，单测里是 ImageIO）。
 * 解出 [w]×[h] 的 0xAARRGGBB 写进 [out]；尺寸对不上或解不了返回 false。
 */
fun interface ImageDecoder {
    fun decode(data: ByteArray, length: Int, w: Int, h: Int, out: IntArray): Boolean
}

/** 远端鼠标指针形状（Cursor 伪编码）。[argb] 里透明处 alpha 为 0。 */
class RemoteCursor(val hotX: Int, val hotY: Int, val width: Int, val height: Int, val argb: IntArray)

/** 可增长的字节缓冲，解压用（重复使用，避免每帧分配）。 */
internal class Scratch {
    var bytes = ByteArray(64 * 1024)
    var ints = IntArray(64 * 64)

    fun bytes(n: Int): ByteArray {
        if (bytes.size < n) bytes = ByteArray(maxOf(n, bytes.size * 2))
        return bytes
    }

    fun ints(n: Int): IntArray {
        if (ints.size < n) ints = IntArray(maxOf(n, ints.size * 2))
        return ints
    }
}

/** 一路持续的 zlib 流（ZRLE 一路、Tight 四路），跨矩形、跨消息保持字典。 */
internal class ZStream {
    private val inflater = Inflater()
    private var compressed = ByteArray(16 * 1024)

    fun reset() = inflater.reset()
    fun end() = inflater.end()

    private fun readCompressed(input: RfbInput, len: Int) {
        if (compressed.size < len) compressed = ByteArray(maxOf(len, compressed.size * 2))
        input.readFully(compressed, 0, len)
        inflater.setInput(compressed, 0, len)
    }

    /** 读 [len] 字节压缩数据，解压出恰好 [outLen] 字节到 [out]。 */
    fun inflateExact(input: RfbInput, len: Int, out: ByteArray, outLen: Int) {
        readCompressed(input, len)
        var produced = 0
        try {
            while (produced < outLen) {
                val n = inflater.inflate(out, produced, outLen - produced)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary() || inflater.finished())) {
                    throw RfbProtocolException(tx(R.string.vnc_not_enough_zlib_data_need_bytes, outLen, produced))
                }
                produced += n
            }
        } catch (e: DataFormatException) {
            throw RfbProtocolException(tx(R.string.vnc_corrupted_zlib_data), e)
        }
    }

    /** 读 [len] 字节压缩数据，全部解压，返回解出的字节数（数据在 [scratch].bytes 里）。 */
    fun inflateAll(input: RfbInput, len: Int, scratch: Scratch, hint: Int): Int {
        readCompressed(input, len)
        var out = scratch.bytes(maxOf(hint, 1024))
        var produced = 0
        try {
            while (true) {
                if (produced == out.size) out = scratch.bytes(out.size * 2).also { if (it !== out) System.arraycopy(out, 0, it, 0, produced) }
                val n = inflater.inflate(out, produced, out.size - produced)
                produced += n
                if (n == 0 && (inflater.needsInput() || inflater.finished() || inflater.needsDictionary())) break
            }
        } catch (e: DataFormatException) {
            throw RfbProtocolException(tx(R.string.vnc_corrupted_zlib_data), e)
        }
        return produced
    }
}

/**
 * 各编码的解码器：从 [RfbInput] 读一个矩形的数据，画进 [Framebuffer]。
 * 只在解码线程上用，内部状态（zlib 流、调色板、临时缓冲）不加锁。
 */
internal class Decoders(
    private val fb: () -> Framebuffer,
    private val images: ImageDecoder?,
) {
    var format: PixelFormat = PixelFormat.ARGB32
        set(value) {
            field = value
            px = PixelReader(value) { colourMap }
        }

    /** 服务端用调色板模式时（SetColourMapEntries）。我们总请求真彩，正常不会用到。 */
    var colourMap: IntArray? = null
    private var px = PixelReader(format) { colourMap }
    private val scratch = Scratch()
    private val zrle = ZStream()
    private val tight = Array(4) { ZStream() }

    /** 统计用：每种编码解了多少个矩形。 */
    val counts = HashMap<Int, Int>()

    fun close() {
        zrle.end()
        tight.forEach(ZStream::end)
    }

    fun decode(input: RfbInput, encoding: Int, x: Int, y: Int, w: Int, h: Int) {
        counts[encoding] = (counts[encoding] ?: 0) + 1
        when (encoding) {
            Encoding.RAW -> raw(input, x, y, w, h)
            Encoding.COPY_RECT -> {
                val sx = input.readU16()
                val sy = input.readU16()
                fb().copy(sx, sy, x, y, w, h)
            }
            Encoding.RRE -> rre(input, x, y, w, h)
            Encoding.HEXTILE -> hextile(input, x, y, w, h)
            Encoding.ZRLE -> zrle(input, x, y, w, h)
            Encoding.TIGHT, Encoding.TIGHT_PNG -> tight(input, x, y, w, h)
            else -> throw RfbProtocolException(tx(R.string.vnc_the_server_used_an_encoding_that, Encoding.name(encoding)))
        }
        fb().markDirty(x, y, w, h)
    }

    // ---- Raw ----

    private fun raw(input: RfbInput, x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val bpp = px.bpp
        val row = scratch.ints(w)
        val f = fb()
        for (r in 0 until h) {
            var c = 0
            while (c < w) {
                // 一次从缓冲里拿尽量多的完整像素
                input.require(bpp)
                val avail = minOf(w - c, (input.lim - input.pos) / bpp)
                var off = input.pos
                for (i in 0 until avail) {
                    row[c + i] = px.pixel(input.buf, off)
                    off += bpp
                }
                input.pos = off
                c += avail
            }
            f.put(x, y + r, w, 1, row)
        }
    }

    // ---- RRE ----

    private fun rre(input: RfbInput, x: Int, y: Int, w: Int, h: Int) {
        val n = input.readU32()
        val f = fb()
        f.fill(x, y, w, h, px.readPixel(input))
        for (i in 0 until n) {
            val c = px.readPixel(input)
            val sx = input.readU16()
            val sy = input.readU16()
            val sw = input.readU16()
            val sh = input.readU16()
            f.fill(x + sx, y + sy, sw, sh, c)
        }
    }

    // ---- Hextile ----

    private var hexBg = 0xFF000000.toInt()
    private var hexFg = 0xFFFFFFFF.toInt()

    private fun hextile(input: RfbInput, x: Int, y: Int, w: Int, h: Int) {
        val f = fb()
        var ty = y
        while (ty < y + h) {
            val th = minOf(16, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(16, x + w - tx)
                val sub = input.readU8()
                if (sub and 1 != 0) {
                    raw(input, tx, ty, tw, th)
                } else {
                    if (sub and 2 != 0) hexBg = px.readPixel(input)
                    f.fill(tx, ty, tw, th, hexBg)
                    if (sub and 4 != 0) hexFg = px.readPixel(input)
                    if (sub and 8 != 0) {
                        val n = input.readU8()
                        val coloured = sub and 16 != 0
                        repeat(n) {
                            val c = if (coloured) px.readPixel(input) else hexFg
                            val xy = input.readU8()
                            val wh = input.readU8()
                            f.fill(tx + (xy ushr 4), ty + (xy and 15), (wh ushr 4) + 1, (wh and 15) + 1, c)
                        }
                    }
                }
                tx += 16
            }
            ty += 16
        }
    }

    // ---- ZRLE ----

    private fun zrle(input: RfbInput, x: Int, y: Int, w: Int, h: Int) {
        val len = input.readU32()
        if (len > 64L * 1024 * 1024) throw RfbProtocolException(tx(R.string.vnc_zrle_data_too_long, len))
        val n = zrle.inflateAll(input, len.toInt(), scratch, w * h * px.cpixelSize + 1024)
        val data = scratch.bytes
        val cps = px.cpixelSize
        val tile = IntArray(64 * 64)
        val palette = IntArray(128)
        val f = fb()
        var p = 0
        fun need(k: Int) {
            if (p + k > n) throw RfbProtocolException(tx(R.string.vnc_zrle_data_truncated))
        }
        var ty = y
        while (ty < y + h) {
            val th = minOf(64, y + h - ty)
            var tx = x
            while (tx < x + w) {
                val tw = minOf(64, x + w - tx)
                val count = tw * th
                need(1)
                val sub = data[p++].toInt() and 0xFF
                when {
                    sub == 0 -> {
                        need(count * cps)
                        for (i in 0 until count) {
                            tile[i] = px.cpixel(data, p)
                            p += cps
                        }
                        f.put(tx, ty, tw, th, tile)
                    }
                    sub == 1 -> {
                        need(cps)
                        f.fill(tx, ty, tw, th, px.cpixel(data, p))
                        p += cps
                    }
                    sub in 2..16 -> {
                        need(sub * cps)
                        for (i in 0 until sub) {
                            palette[i] = px.cpixel(data, p)
                            p += cps
                        }
                        val bits = if (sub == 2) 1 else if (sub <= 4) 2 else 4
                        val mask = (1 shl bits) - 1
                        val rowBytes = (tw * bits + 7) / 8
                        need(rowBytes * th)
                        for (r in 0 until th) {
                            var bitPos = 0
                            val rowStart = p + r * rowBytes
                            for (c in 0 until tw) {
                                val byte = data[rowStart + (bitPos ushr 3)].toInt() and 0xFF
                                val idx = (byte ushr (8 - bits - (bitPos and 7))) and mask
                                tile[r * tw + c] = palette[idx]
                                bitPos += bits
                            }
                        }
                        p += rowBytes * th
                        f.put(tx, ty, tw, th, tile)
                    }
                    sub == 128 -> {
                        var i = 0
                        while (i < count) {
                            need(cps)
                            val c = px.cpixel(data, p)
                            p += cps
                            var run = 1
                            while (true) {
                                need(1)
                                val b = data[p++].toInt() and 0xFF
                                run += b
                                if (b != 255) break
                            }
                            if (i + run > count) throw RfbProtocolException(tx(R.string.vnc_zrle_run_out_of_bounds))
                            java.util.Arrays.fill(tile, i, i + run, c)
                            i += run
                        }
                        f.put(tx, ty, tw, th, tile)
                    }
                    sub >= 130 -> {
                        val size = sub - 128
                        need(size * cps)
                        for (i in 0 until size) {
                            palette[i] = px.cpixel(data, p)
                            p += cps
                        }
                        var i = 0
                        while (i < count) {
                            need(1)
                            val b = data[p++].toInt() and 0xFF
                            val idx = b and 0x7F
                            if (idx >= size) throw RfbProtocolException(tx(R.string.vnc_zrle_palette_index_out_of_bounds))
                            var run = 1
                            if (b and 0x80 != 0) {
                                while (true) {
                                    need(1)
                                    val r = data[p++].toInt() and 0xFF
                                    run += r
                                    if (r != 255) break
                                }
                            }
                            if (i + run > count) throw RfbProtocolException(tx(R.string.vnc_zrle_run_out_of_bounds))
                            java.util.Arrays.fill(tile, i, i + run, palette[idx])
                            i += run
                        }
                        f.put(tx, ty, tw, th, tile)
                    }
                    else -> throw RfbProtocolException(tx(R.string.vnc_illegal_zrle_sub_encoding, sub))
                }
                tx += 64
            }
            ty += 64
        }
    }

    // ---- Tight ----

    /** Tight 的 TPIXEL：888 真彩时固定 3 字节、按 R G B 排列（与像素格式的移位无关），否则是完整像素。 */
    private val tight888: Boolean
        get() = format.compactPixel && format.redShift % 8 == 0 && format.greenShift % 8 == 0 && format.blueShift % 8 == 0

    private fun tpixelSize() = if (tight888) 3 else px.bpp

    private fun tpixel(b: ByteArray, off: Int): Int =
        if (tight888) {
            (0xFF shl 24) or ((b[off].toInt() and 0xFF) shl 16) or ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off + 2].toInt() and 0xFF)
        } else {
            px.pixel(b, off)
        }

    private fun readTpixel(input: RfbInput): Int {
        val n = tpixelSize()
        input.require(n)
        val v = tpixel(input.buf, input.pos)
        input.pos += n
        return v
    }

    private fun readCompactLength(input: RfbInput): Int {
        var b = input.readU8()
        var len = b and 0x7F
        if (b and 0x80 != 0) {
            b = input.readU8()
            len = len or ((b and 0x7F) shl 7)
            if (b and 0x80 != 0) len = len or (input.readU8() shl 14)
        }
        return len
    }

    private fun tight(input: RfbInput, x: Int, y: Int, w: Int, h: Int) {
        var ctl = input.readU8()
        for (i in 0 until 4) {
            if (ctl and 1 != 0) tight[i].reset()
            ctl = ctl ushr 1
        }
        val f = fb()
        when (ctl) {
            0x08 -> f.fill(x, y, w, h, readTpixel(input))
            0x09, 0x0A -> {
                val len = readCompactLength(input)
                val data = scratch.bytes(len)
                input.readFully(data, 0, len)
                val out = IntArray(w * h)
                val dec = images ?: throw RfbProtocolException(tx(R.string.vnc_no_image_decoder_available_tight_jpeg))
                if (!dec.decode(data, len, w, h, out)) throw RfbProtocolException(tx(R.string.vnc_failed_to_decode_tight, if (ctl == 9) "JPEG" else "PNG"))
                f.put(x, y, w, h, out)
            }
            else -> {
                if (ctl > 0x07) throw RfbProtocolException(tx(R.string.vnc_illegal_tight_compression_control_0x, ctl.toString(16)))
                tightBasic(input, ctl, x, y, w, h)
            }
        }
    }

    private fun tightBasic(input: RfbInput, ctl: Int, x: Int, y: Int, w: Int, h: Int) {
        val stream = tight[ctl and 3]
        val filter = if (ctl and 4 != 0) input.readU8() else 0
        val tps = tpixelSize()
        var palette: IntArray? = null
        var rowSize = w * tps
        when (filter) {
            0, 2 -> {}
            1 -> {
                val n = input.readU8() + 1
                palette = IntArray(n) { readTpixel(input) }
                rowSize = if (n <= 2) (w + 7) / 8 else w
            }
            else -> throw RfbProtocolException(tx(R.string.vnc_illegal_tight_filter, filter))
        }
        val size = rowSize * h
        val data = scratch.bytes(size)
        if (size < 12) {
            input.readFully(data, 0, size)
        } else {
            stream.inflateExact(input, readCompactLength(input), data, size)
        }
        val out = scratch.ints(w * h)
        when {
            palette != null && palette.size <= 2 -> {
                for (r in 0 until h) {
                    val o = r * rowSize
                    for (c in 0 until w) {
                        val bit = (data[o + (c ushr 3)].toInt() ushr (7 - (c and 7))) and 1
                        out[r * w + c] = palette[minOf(bit, palette.size - 1)]
                    }
                }
            }
            palette != null -> {
                for (i in 0 until w * h) {
                    val idx = data[i].toInt() and 0xFF
                    if (idx >= palette.size) throw RfbProtocolException(tx(R.string.vnc_tight_palette_index_out_of_bounds))
                    out[i] = palette[idx]
                }
            }
            filter == 2 -> gradient(data, w, h, out)
            else -> for (i in 0 until w * h) out[i] = tpixel(data, i * tps)
        }
        fb().put(x, y, w, h, out, 0, w)
    }

    /** Tight 的梯度过滤：每个分量 = 差值 + clamp(左 + 上 − 左上)。 */
    private fun gradient(data: ByteArray, w: Int, h: Int, out: IntArray) {
        val fmt = format
        val maxes = if (tight888) intArrayOf(255, 255, 255) else intArrayOf(fmt.redMax, fmt.greenMax, fmt.blueMax)
        val shifts = intArrayOf(fmt.redShift, fmt.greenShift, fmt.blueShift)
        val tps = tpixelSize()
        val prev = IntArray(w * 3)
        val cur = IntArray(w * 3)
        for (r in 0 until h) {
            for (c in 0 until w) {
                val off = (r * w + c) * tps
                val diff = IntArray(3)
                if (tight888) {
                    for (k in 0 until 3) diff[k] = data[off + k].toInt() and 0xFF
                } else {
                    val raw = rawPixel(data, off)
                    for (k in 0 until 3) diff[k] = (raw ushr shifts[k]) and maxes[k]
                }
                for (k in 0 until 3) {
                    val left = if (c > 0) cur[(c - 1) * 3 + k] else 0
                    val up = prev[c * 3 + k]
                    val upLeft = if (c > 0) prev[(c - 1) * 3 + k] else 0
                    val est = (left + up - upLeft).coerceIn(0, maxes[k])
                    cur[c * 3 + k] = (diff[k] + est) and maxes[k]
                }
                out[r * w + c] = if (tight888) {
                    (0xFF shl 24) or (cur[c * 3] shl 16) or (cur[c * 3 + 1] shl 8) or cur[c * 3 + 2]
                } else {
                    fmt.toArgb((cur[c * 3] shl shifts[0]) or (cur[c * 3 + 1] shl shifts[1]) or (cur[c * 3 + 2] shl shifts[2]), null)
                }
            }
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
    }

    private fun rawPixel(b: ByteArray, off: Int): Int {
        val fmt = format
        return when (fmt.bytesPerPixel) {
            1 -> b[off].toInt() and 0xFF
            2 -> if (fmt.bigEndian) ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
            else ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
            else -> if (fmt.bigEndian) ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
            else ((b[off + 3].toInt() and 0xFF) shl 24) or ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
        }
    }

    // ---- Cursor 伪编码 ----

    fun cursor(input: RfbInput, hotX: Int, hotY: Int, w: Int, h: Int): RemoteCursor? {
        if (w == 0 || h == 0) return null
        val argb = IntArray(w * h) { px.readPixel(input) }
        val rowBytes = (w + 7) / 8
        val mask = input.readBytes(rowBytes * h)
        for (r in 0 until h) for (c in 0 until w) {
            val bit = (mask[r * rowBytes + (c ushr 3)].toInt() ushr (7 - (c and 7))) and 1
            if (bit == 0) argb[r * w + c] = 0
        }
        return RemoteCursor(hotX, hotY, w, h, argb)
    }
}
