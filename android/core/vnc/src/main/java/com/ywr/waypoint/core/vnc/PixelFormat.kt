package com.ywr.waypoint.core.vnc

/**
 * RFB 像素格式（RFC 6143 §7.4）。客户端解码出来的统一是 `0xFFRRGGBB`（Android ARGB_8888 的 int 形式）。
 */
data class PixelFormat(
    val bitsPerPixel: Int,
    val depth: Int,
    val bigEndian: Boolean,
    val trueColor: Boolean,
    val redMax: Int,
    val greenMax: Int,
    val blueMax: Int,
    val redShift: Int,
    val greenShift: Int,
    val blueShift: Int,
) {
    val bytesPerPixel: Int get() = bitsPerPixel / 8

    /**
     * ZRLE 的 CPIXEL / Tight 的 TPIXEL 是不是压成 3 字节：32 位真彩、depth ≤ 24、三个分量都是 8 位。
     * 返回值 > 0 表示压缩，并给出低位字节在 4 字节像素里的起点（0 = 用低 3 字节，1 = 用高 3 字节）。
     */
    internal val compactPixel: Boolean
        get() = trueColor && bitsPerPixel == 32 && depth <= 24 &&
            redMax == 255 && greenMax == 255 && blueMax == 255

    /** 3 字节 CPIXEL 取的是 4 字节像素里「有颜色」的那三个字节。 */
    internal val compactUsesHighBytes: Boolean
        get() = minOf(redShift, greenShift, blueShift) >= 8

    fun write(m: RfbMessage) {
        m.u8(bitsPerPixel).u8(depth).u8(if (bigEndian) 1 else 0).u8(if (trueColor) 1 else 0)
            .u16(redMax).u16(greenMax).u16(blueMax).u8(redShift).u8(greenShift).u8(blueShift).pad(3)
    }

    /** 把一个原始像素值（已按字节序拼好）转成 0xFFRRGGBB。 */
    internal fun toArgb(v: Int, palette: IntArray?): Int {
        if (!trueColor) return palette?.getOrNull(v) ?: (0xFF000000.toInt())
        val r = scale((v ushr redShift) and redMax, redMax)
        val g = scale((v ushr greenShift) and greenMax, greenMax)
        val b = scale((v ushr blueShift) and blueMax, blueMax)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun scale(c: Int, max: Int): Int = if (max == 255) c else if (max == 0) 0 else (c * 255 + max / 2) / max

    /** 我们自己的格式：每像素 4 字节、小端、BGRX 排列，解出来几乎不用换算。 */
    internal val isNativeArgb: Boolean
        get() = trueColor && bitsPerPixel == 32 && !bigEndian && redMax == 255 && greenMax == 255 && blueMax == 255 &&
            redShift == 16 && greenShift == 8 && blueShift == 0

    companion object {
        fun read(input: RfbInput): PixelFormat {
            val f = PixelFormat(
                bitsPerPixel = input.readU8(),
                depth = input.readU8(),
                bigEndian = input.readU8() != 0,
                trueColor = input.readU8() != 0,
                redMax = input.readU16(),
                greenMax = input.readU16(),
                blueMax = input.readU16(),
                redShift = input.readU8(),
                greenShift = input.readU8(),
                blueShift = input.readU8(),
            )
            input.skip(3)
            return f
        }

        /** 32 位真彩（默认）。 */
        val ARGB32 = PixelFormat(32, 24, false, true, 255, 255, 255, 16, 8, 0)

        /** 16 位 RGB565：带宽减半，用于「低画质」。 */
        val RGB565 = PixelFormat(16, 16, false, true, 31, 63, 31, 11, 5, 0)

        /** 8 位 BGR233：带宽四分之一，最省流量。 */
        val BGR233 = PixelFormat(8, 8, false, true, 7, 7, 3, 0, 3, 6)
    }
}

/**
 * 按当前像素格式从输入里读像素。解码器热路径都走这里，所以把 [PixelFormat] 的判断提前算好。
 */
internal class PixelReader(val format: PixelFormat, private val palette: () -> IntArray?) {
    val bpp = format.bytesPerPixel
    private val native = format.isNativeArgb
    val compact = format.compactPixel
    private val compactHigh = format.compactUsesHighBytes

    /** CPIXEL / TPIXEL 的字节数。 */
    val cpixelSize = if (compact) 3 else bpp

    /** 从 [b] 的 [off] 处取一个完整像素（bpp 字节）。 */
    fun pixel(b: ByteArray, off: Int): Int {
        if (native) {
            return (0xFF shl 24) or ((b[off + 2].toInt() and 0xFF) shl 16) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
        }
        val raw = when (bpp) {
            1 -> b[off].toInt() and 0xFF
            2 -> if (format.bigEndian) ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
            else ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
            else -> if (format.bigEndian) {
                ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
                    ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)
            } else {
                ((b[off + 3].toInt() and 0xFF) shl 24) or ((b[off + 2].toInt() and 0xFF) shl 16) or
                    ((b[off + 1].toInt() and 0xFF) shl 8) or (b[off].toInt() and 0xFF)
            }
        }
        return format.toArgb(raw, palette())
    }

    /** 从 [b] 的 [off] 处取一个 CPIXEL（3 字节压缩时按字节序拼回 4 字节像素再换算）。 */
    fun cpixel(b: ByteArray, off: Int): Int {
        if (!compact) return pixel(b, off)
        val b0 = b[off].toInt() and 0xFF
        val b1 = b[off + 1].toInt() and 0xFF
        val b2 = b[off + 2].toInt() and 0xFF
        // 3 字节按线上顺序排列：小端时是像素的低→高字节，大端时是高→低
        val raw = if (!format.bigEndian) {
            if (compactHigh) (b0 shl 8) or (b1 shl 16) or (b2 shl 24) else b0 or (b1 shl 8) or (b2 shl 16)
        } else {
            if (compactHigh) (b0 shl 24) or (b1 shl 16) or (b2 shl 8) else (b0 shl 16) or (b1 shl 8) or b2
        }
        return format.toArgb(raw, null)
    }

    fun readPixel(input: RfbInput): Int {
        input.require(bpp)
        val v = pixel(input.buf, input.pos)
        input.pos += bpp
        return v
    }

    fun readCpixel(input: RfbInput): Int {
        input.require(cpixelSize)
        val v = cpixel(input.buf, input.pos)
        input.pos += cpixelSize
        return v
    }
}
