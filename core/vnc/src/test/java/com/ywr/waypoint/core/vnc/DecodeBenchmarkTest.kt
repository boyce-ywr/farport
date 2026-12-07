package com.ywr.waypoint.core.vnc

import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.Deflater
import javax.imageio.ImageIO

/**
 * 解码吞吐（JVM 上，给 D10「1080p@30fps」的解码侧一个数量级参考；真机 ARM 需另测）。
 * 只打印、宽松断言（每帧 < 1 s），不会因为机器慢而失败。
 */
class DecodeBenchmarkTest {
    private val w = 1920
    private val h = 1080

    private fun frame(seed: Int): IntArray {
        // 「桌面 + 一块照片」：大面积纯色 + 渐变 + 1/4 屏噪点
        val r = Random(seed.toLong())
        return IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                x < w / 2 && y < h / 2 -> 0xFF000000.toInt() or r.nextInt(0xFFFFFF)
                y > h * 3 / 4 -> 0xFF000000.toInt() or ((x * 255 / w) shl 16) or ((y * 255 / h) shl 8) or seed
                else -> 0xFF2A3B4C.toInt()
            }
        }
    }

    private fun zrle(p: IntArray, d: Deflater): ByteArray {
        val raw = ByteArrayOutputStream()
        for (ty in 0 until h step 64) for (tx in 0 until w step 64) {
            val tw = minOf(64, w - tx)
            val th = minOf(64, h - ty)
            raw.write(0)
            for (yy in ty until ty + th) for (xx in tx until tx + tw) {
                val c = p[yy * w + xx]
                raw.write(c and 0xFF); raw.write((c ushr 8) and 0xFF); raw.write((c ushr 16) and 0xFF)
            }
        }
        d.setInput(raw.toByteArray())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = d.deflate(buf, 0, buf.size, Deflater.SYNC_FLUSH)
            out.write(buf, 0, n)
            if (n < buf.size) break
        }
        val z = out.toByteArray()
        return RfbMessage().s32(z.size).bytes(z).toByteArray()
    }

    private fun jpeg(p: IntArray): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, w, h, p, 0, w)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(img, "jpg", it) }.toByteArray()
        val m = RfbMessage().u8(0x90)
        val len = bytes.size
        m.u8((len and 0x7F) or 0x80).u8(((len ushr 7) and 0x7F) or 0x80).u8(len ushr 14)
        return m.bytes(bytes).toByteArray()
    }

    @Test
    fun fullHdDecodeThroughput() {
        val fb = Framebuffer(w, h)
        val images = ImageDecoder { data, len, iw, ih, out ->
            val img = ImageIO.read(ByteArrayInputStream(data, 0, len)) ?: return@ImageDecoder false
            img.getRGB(0, 0, iw, ih, out, 0, iw)
            true
        }
        val dec = Decoders({ fb }, images)
        val d = Deflater(1)
        val frames = (0 until 6).map { frame(it) }
        val zrleFrames = frames.map { zrle(it, d) }
        val jpegFrames = frames.map { jpeg(it) }
        fun bench(name: String, enc: Int, data: List<ByteArray>) {
            // 预热
            data.take(2).forEach { dec.decode(RfbInput(ByteArrayInputStream(it)), enc, 0, 0, w, h) }
            val t0 = System.nanoTime()
            data.drop(2).forEach { dec.decode(RfbInput(ByteArrayInputStream(it)), enc, 0, 0, w, h) }
            val ms = (System.nanoTime() - t0) / 1e6 / (data.size - 2)
            println("[bench] 1920×1080 $name：每帧 %.1f ms（≈ %.0f fps），每帧 %.0f KB".format(ms, 1000 / ms, data.map { it.size }.average() / 1024))
            assertTrue(ms < 1000)
        }
        bench("ZRLE（raw 子编码 + zlib-1）", Encoding.ZRLE, zrleFrames)
        bench("Tight JPEG（ImageIO 解码）", Encoding.TIGHT, jpegFrames)
    }
}
