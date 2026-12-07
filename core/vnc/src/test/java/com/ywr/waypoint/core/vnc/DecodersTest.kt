package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import javax.imageio.ImageIO

/** 各编码的解码：在测试里按协议把像素编码成字节，再交给解码器，逐像素核对。 */
class DecodersTest {
    private val fb = Framebuffer(80, 70)
    private val jvmImages = ImageDecoder { data, len, w, h, out ->
        val img = ImageIO.read(ByteArrayInputStream(data, 0, len)) ?: return@ImageDecoder false
        if (img.width != w || img.height != h) return@ImageDecoder false
        img.getRGB(0, 0, w, h, out, 0, w)
        true
    }
    private val dec = Decoders({ fb }, jvmImages)

    private fun input(b: ByteArray) = RfbInput(ByteArrayInputStream(b), 4096)

    /** 我们请求的像素格式（ARGB32，小端 BGRX）。 */
    private fun px(m: RfbMessage, argb: Int) = m.u8(argb and 0xFF).u8((argb ushr 8) and 0xFF).u8((argb ushr 16) and 0xFF).u8(0)

    /** ZRLE 的 CPIXEL：3 字节，小端低 3 字节。 */
    private fun cpx(m: RfbMessage, argb: Int) = m.u8(argb and 0xFF).u8((argb ushr 8) and 0xFF).u8((argb ushr 16) and 0xFF)

    /** Tight 的 TPIXEL：R G B。 */
    private fun tpx(m: RfbMessage, argb: Int) = m.u8((argb ushr 16) and 0xFF).u8((argb ushr 8) and 0xFF).u8(argb and 0xFF)

    private fun color(x: Int, y: Int) = (0xFF shl 24) or ((x * 3 and 0xFF) shl 16) or ((y * 5 and 0xFF) shl 8) or ((x + y) and 0xFF)

    private fun assertRegion(x: Int, y: Int, w: Int, h: Int, expect: (Int, Int) -> Int) {
        for (r in 0 until h) for (c in 0 until w) {
            assertEquals("($c,$r)", Integer.toHexString(expect(c, r)), Integer.toHexString(fb.pixel(x + c, y + r)))
        }
    }

    @Test
    fun raw() {
        val m = RfbMessage()
        for (r in 0 until 30) for (c in 0 until 50) px(m, color(c, r))
        dec.decode(input(m.toByteArray()), Encoding.RAW, 5, 6, 50, 30)
        assertRegion(5, 6, 50, 30, ::color)
        assertEquals(listOf(Rect(5, 6, 50, 30)), fb.takeDirty())
    }

    @Test
    fun rawIsClippedToFramebuffer() {
        val m = RfbMessage()
        for (r in 0 until 10) for (c in 0 until 10) px(m, color(c, r))
        // 越界的矩形：只画框内部分，不抛异常
        dec.decode(input(m.toByteArray()), Encoding.RAW, 75, 65, 10, 10)
        assertRegion(75, 65, 5, 5, ::color)
    }

    @Test
    fun rawIn16BitColour() {
        dec.format = PixelFormat.RGB565
        val m = RfbMessage()
        // 纯红 0xF800，小端
        repeat(4) { m.u8(0x00).u8(0xF8) }
        dec.decode(input(m.toByteArray()), Encoding.RAW, 0, 0, 2, 2)
        assertEquals(0xFFFF0000.toInt(), fb.pixel(1, 1))
    }

    @Test
    fun copyRectOverlapping() {
        for (r in 0 until 70) for (c in 0 until 80) fb.pixels[r * 80 + c] = color(c, r)
        // 向下向右挪 3 像素（重叠）
        dec.decode(input(RfbMessage().u16(10).u16(10).toByteArray()), Encoding.COPY_RECT, 13, 13, 20, 20)
        assertRegion(13, 13, 20, 20) { c, r -> color(c + 10, r + 10) }
    }

    @Test
    fun rre() {
        val m = RfbMessage().s32(2)
        px(m, 0xFF112233.toInt())
        px(m, 0xFFFF0000.toInt()); m.u16(1).u16(1).u16(2).u16(2)
        px(m, 0xFF00FF00.toInt()); m.u16(5).u16(0).u16(1).u16(3)
        dec.decode(input(m.toByteArray()), Encoding.RRE, 0, 0, 8, 4)
        assertEquals(0xFF112233.toInt(), fb.pixel(0, 0))
        assertEquals(0xFFFF0000.toInt(), fb.pixel(2, 2))
        assertEquals(0xFF00FF00.toInt(), fb.pixel(5, 2))
        assertEquals(0xFF112233.toInt(), fb.pixel(7, 3))
    }

    @Test
    fun hextile() {
        // 两个 tile：第一个 raw，第二个背景 + 前景单色子矩形 + 彩色子矩形
        val m = RfbMessage()
        m.u8(1)
        for (r in 0 until 16) for (c in 0 until 16) px(m, color(c, r))
        m.u8(2 or 4 or 8)
        px(m, 0xFF000080.toInt())
        px(m, 0xFFFFFF00.toInt())
        m.u8(1).u8((2 shl 4) or 3).u8((3 shl 4) or 1) // (2,3) 4×2
        m.u8(2 or 8 or 16)
        px(m, 0xFF101010.toInt())
        m.u8(1)
        px(m, 0xFFABCDEF.toInt()); m.u8(0).u8(0)
        dec.decode(input(m.toByteArray()), Encoding.HEXTILE, 0, 0, 40, 16)
        assertRegion(0, 0, 16, 16, ::color)
        assertEquals(0xFF000080.toInt(), fb.pixel(16, 0))
        assertEquals(0xFFFFFF00.toInt(), fb.pixel(16 + 2, 3))
        assertEquals(0xFFFFFF00.toInt(), fb.pixel(16 + 5, 4))
        assertEquals(0xFF000080.toInt(), fb.pixel(16 + 6, 4))
        assertEquals(0xFFABCDEF.toInt(), fb.pixel(32, 0))
        assertEquals(0xFF101010.toInt(), fb.pixel(39, 15))
    }

    private val zrleDeflater = Deflater()

    private fun deflateSync(d: Deflater, raw: ByteArray): ByteArray {
        d.setInput(raw)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = d.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
            out.write(buf, 0, n)
            if (n < buf.size) break
        }
        return out.toByteArray()
    }

    @Test
    fun zrleAllSubencodings() {
        // 矩形 70×64：第一块 tile 64×64，第二块 6×64。逐 tile 用不同子编码
        val a = 0xFF102030.toInt()
        val b = 0xFFF0E0D0.toInt()
        val c = 0xFF00AA00.toInt()

        fun tileData(sub: Int, w: Int, h: Int): RfbMessage {
            val m = RfbMessage().u8(sub)
            when (sub) {
                0 -> for (r in 0 until h) for (col in 0 until w) cpx(m, color(col, r))
                1 -> cpx(m, a)
                3 -> { // 3 色调色板，2 位/像素
                    cpx(m, a); cpx(m, b); cpx(m, c)
                    for (r in 0 until h) {
                        var bits = 0
                        var n = 0
                        for (col in 0 until w) {
                            bits = (bits shl 2) or ((col + r) % 3)
                            n += 2
                            if (n == 8) { m.u8(bits); bits = 0; n = 0 }
                        }
                        if (n > 0) m.u8(bits shl (8 - n))
                    }
                }
                128 -> { // 普通 RLE：前一半 a，后一半 b（游程 > 255，需要多字节长度）
                    val half = w * h / 2
                    for ((col, len) in listOf(a to half, b to w * h - half)) {
                        cpx(m, col)
                        var left = len - 1
                        while (left >= 255) { m.u8(255); left -= 255 }
                        m.u8(left)
                    }
                }
                130 -> { // 调色板 RLE：2 色，交替 1 像素（不带游程）与长游程
                    cpx(m, b); cpx(m, c)
                    m.u8(0) // 单个 b
                    m.u8(0x81) // c 的游程
                    var left = w * h - 1 - 1
                    while (left >= 255) { m.u8(255); left -= 255 }
                    m.u8(left)
                }
            }
            return m
        }

        for (sub in listOf(0, 1, 3, 128, 130)) {
            val raw = RfbMessage()
            val t1 = tileData(sub, 64, 64).toByteArray()
            val t2 = tileData(if (sub == 0) 1 else 0, 6, 64).toByteArray()
            raw.bytes(t1).bytes(t2)
            val z = deflateSync(zrleDeflater, raw.toByteArray())
            dec.decode(input(RfbMessage().s32(z.size).bytes(z).toByteArray()), Encoding.ZRLE, 2, 3, 70, 64)
            val expect: (Int, Int) -> Int = when (sub) {
                0 -> ::color
                1 -> { _, _ -> a }
                3 -> { col, r -> listOf(a, b, c)[(col + r) % 3] }
                128 -> { col, r -> if (r * 64 + col < 64 * 64 / 2) a else b }
                else -> { col, r -> if (r == 0 && col == 0) b else c }
            }
            assertRegion(2, 3, 64, 64, expect)
            if (sub == 0) assertRegion(66, 3, 6, 64) { _, _ -> a } else assertRegion(66, 3, 6, 64, ::color)
        }
    }

    private val tightDeflaters = Array(4) { Deflater() }

    private fun compact(m: RfbMessage, len: Int) {
        m.u8((len and 0x7F) or if (len > 0x7F) 0x80 else 0)
        if (len > 0x7F) {
            m.u8(((len ushr 7) and 0x7F) or if (len > 0x3FFF) 0x80 else 0)
            if (len > 0x3FFF) m.u8(len ushr 14)
        }
    }

    @Test
    fun tightFill() {
        val m = RfbMessage().u8(0x80)
        tpx(m, 0xFF4080C0.toInt())
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 1, 1, 10, 10)
        assertRegion(1, 1, 10, 10) { _, _ -> 0xFF4080C0.toInt() }
    }

    @Test
    fun tightBasicCopyAcrossRectsKeepsStream() {
        repeat(2) { round ->
            val raw = RfbMessage()
            for (r in 0 until 20) for (c in 0 until 30) tpx(raw, color(c + round, r))
            val z = deflateSync(tightDeflaters[1], raw.toByteArray())
            val m = RfbMessage().u8(0x01 shl 4) // stream 1，无显式过滤器
            compact(m, z.size)
            m.bytes(z)
            dec.decode(input(m.toByteArray()), Encoding.TIGHT, 0, 0, 30, 20)
            assertRegion(0, 0, 30, 20) { c, r -> color(c + round, r) }
        }
    }

    @Test
    fun tightResetFlagResetsStream() {
        // 先用 stream 0 解一次，然后服务端「重置」stream 0 并用新的 deflater
        tightBasicCopyAcrossRectsKeepsStream()
        val fresh = Deflater()
        val raw = RfbMessage()
        for (i in 0 until 16 * 16) tpx(raw, 0xFF00FF00.toInt())
        val z = deflateSync(fresh, raw.toByteArray())
        val m = RfbMessage().u8(0x02 or (0x01 shl 4)) // 重置 stream 1，用 stream 1
        compact(m, z.size)
        m.bytes(z)
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 0, 0, 16, 16)
        assertRegion(0, 0, 16, 16) { _, _ -> 0xFF00FF00.toInt() }
    }

    @Test
    fun tightMonoPalette() {
        val w = 13
        val h = 4
        val m = RfbMessage().u8(0x40).u8(1).u8(1) // 显式过滤器 = 调色板，2 色
        tpx(m, 0xFF000000.toInt()); tpx(m, 0xFFFFFFFF.toInt())
        val rows = RfbMessage()
        for (r in 0 until h) {
            var bits = 0
            for (c in 0 until 16) bits = (bits shl 1) or if (c < w && (c + r) % 2 == 0) 1 else 0
            rows.u16(bits)
        }
        // 2 字节/行 × 4 行 = 8 < 12，不压缩
        m.bytes(rows.toByteArray())
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 0, 0, w, h)
        assertRegion(0, 0, w, h) { c, r -> if ((c + r) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
    }

    @Test
    fun tightPaletteCompressed() {
        val w = 40
        val h = 10
        val pal = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF808080.toInt())
        val m = RfbMessage().u8((2 shl 4) or 0x40).u8(1).u8(pal.size - 1)
        pal.forEach { tpx(m, it) }
        val idx = ByteArray(w * h) { ((it % w + it / w) % 4).toByte() }
        val z = deflateSync(tightDeflaters[2], idx)
        compact(m, z.size)
        m.bytes(z)
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 3, 3, w, h)
        assertRegion(3, 3, w, h) { c, r -> pal[(c + r) % 4] }
    }

    @Test
    fun tightGradient() {
        val w = 20
        val h = 15
        val expect = Array(h) { r -> IntArray(w) { c -> color(c * 2, r * 3) } }
        // 编码端：差值 = 实际 − 预测（逐分量，mod 256）
        val data = ByteArray(w * h * 3)
        fun comp(r: Int, c: Int, k: Int): Int = if (r < 0 || c < 0) 0 else (expect[r][c] ushr (16 - 8 * k)) and 0xFF
        for (r in 0 until h) for (c in 0 until w) for (k in 0 until 3) {
            val est = (comp(r, c - 1, k) + comp(r - 1, c, k) - comp(r - 1, c - 1, k)).coerceIn(0, 255)
            data[(r * w + c) * 3 + k] = (comp(r, c, k) - est).toByte()
        }
        val m = RfbMessage().u8((3 shl 4) or 0x40).u8(2)
        val z = deflateSync(tightDeflaters[3], data)
        compact(m, z.size)
        m.bytes(z)
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 0, 0, w, h)
        assertRegion(0, 0, w, h) { c, r -> expect[r][c] }
    }

    private fun image(format: String, w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (r in 0 until h) for (c in 0 until w) img.setRGB(c, r, if (c < w / 2) 0xFF0000 else 0x0000FF)
        return ByteArrayOutputStream().also { ImageIO.write(img, format, it) }.toByteArray()
    }

    @Test
    fun tightJpeg() {
        val jpeg = image("jpg", 32, 16)
        assertTrue(jpeg.size > 0x7F) // 长度用到 2 字节的紧凑编码
        val m = RfbMessage().u8(0x90)
        compact(m, jpeg.size)
        m.bytes(jpeg)
        dec.decode(input(m.toByteArray()), Encoding.TIGHT, 10, 10, 32, 16)
        // JPEG 有损：只比较大致颜色
        val left = fb.pixel(12, 18)
        val right = fb.pixel(38, 18)
        assertTrue(((left ushr 16) and 0xFF) > 200 && (left and 0xFF) < 60)
        assertTrue((right and 0xFF) > 200 && ((right ushr 16) and 0xFF) < 60)
    }

    @Test
    fun tightPng() {
        val png = image("png", 20, 8)
        val m = RfbMessage().u8(0xA0)
        compact(m, png.size)
        m.bytes(png)
        dec.decode(input(m.toByteArray()), Encoding.TIGHT_PNG, 0, 0, 20, 8)
        assertRegion(0, 0, 20, 8) { c, _ -> if (c < 10) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
    }

    @Test
    fun cursorMask() {
        val m = RfbMessage()
        for (i in 0 until 9 * 2) px(m, 0xFF123456.toInt())
        // 9 像素宽 → 每行 2 字节掩码
        m.u8(0b10000000).u8(0b10000000) // 第 0 行：第 0、8 列不透明
        m.u8(0b01111111).u8(0)
        val cur = dec.cursor(input(m.toByteArray()), 4, 5, 9, 2)!!
        assertEquals(4, cur.hotX)
        assertEquals(0xFF123456.toInt(), cur.argb[0])
        assertEquals(0, cur.argb[1])
        assertEquals(0xFF123456.toInt(), cur.argb[8])
        assertEquals(0, cur.argb[9])
        assertEquals(0xFF123456.toInt(), cur.argb[10])
    }
}
