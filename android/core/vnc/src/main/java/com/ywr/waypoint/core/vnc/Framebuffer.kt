package com.ywr.waypoint.core.vnc

/** 一个矩形（帧缓冲坐标）。 */
data class Rect(val x: Int, val y: Int, val w: Int, val h: Int) {
    val right get() = x + w
    val bottom get() = y + h
    val area: Long get() = w.toLong() * h

    fun union(o: Rect): Rect {
        val l = minOf(x, o.x)
        val t = minOf(y, o.y)
        return Rect(l, t, maxOf(right, o.right) - l, maxOf(bottom, o.bottom) - t)
    }
}

/**
 * 客户端的帧缓冲：一块 `0xFFRRGGBB` 的 int 数组。解码线程写，渲染方在 [lock] 里读脏区域。
 *
 * 脏区域按「一次 FramebufferUpdate」收集：解码时每画一个矩形就 [markDirty]，
 * 整条消息处理完后 [takeDirty] 一次性交给渲染方，渲染方只把这些矩形拷进 Bitmap。
 * 矩形太多（> [MAX_DIRTY]）时合并成外接矩形，避免一次更新拷几百次。
 */
class Framebuffer(width: Int, height: Int) {
    val lock = Any()

    var width = width
        private set
    var height = height
        private set

    /** 行优先，步长 = [width]。 */
    var pixels = IntArray(width * height)
        private set

    private val dirty = ArrayList<Rect>()

    fun resize(w: Int, h: Int): Unit = synchronized(lock) {
        if (w == width && h == height) return
        val old = pixels
        val oldW = width
        val oldH = height
        pixels = IntArray(w * h)
        for (y in 0 until minOf(h, oldH)) System.arraycopy(old, y * oldW, pixels, y * w, minOf(w, oldW))
        width = w
        height = h
        dirty.clear()
        dirty += Rect(0, 0, w, h)
    }

    /** 把矩形裁到帧缓冲内；完全在外面返回 null。服务端偶尔会发越界的矩形，不能让它写坏内存。 */
    fun clip(x: Int, y: Int, w: Int, h: Int): Rect? {
        val l = x.coerceAtLeast(0)
        val t = y.coerceAtLeast(0)
        val r = (x + w).coerceAtMost(width)
        val b = (y + h).coerceAtMost(height)
        return if (r <= l || b <= t) null else Rect(l, t, r - l, b - t)
    }

    fun fill(x: Int, y: Int, w: Int, h: Int, argb: Int) {
        val c = clip(x, y, w, h) ?: return
        val p = pixels
        val stride = width
        for (row in c.y until c.bottom) {
            val o = row * stride + c.x
            java.util.Arrays.fill(p, o, o + c.w, argb)
        }
    }

    /** 从 [src]（步长 [srcStride]）拷一块到 (x, y)。 */
    fun put(x: Int, y: Int, w: Int, h: Int, src: IntArray, srcOffset: Int = 0, srcStride: Int = w) {
        val c = clip(x, y, w, h) ?: return
        val dx = c.x - x
        val dy = c.y - y
        for (row in 0 until c.h) {
            System.arraycopy(src, srcOffset + (row + dy) * srcStride + dx, pixels, (c.y + row) * width + c.x, c.w)
        }
    }

    /** CopyRect：从 (sx, sy) 拷到 (x, y)，源与目标可以重叠。 */
    fun copy(sx: Int, sy: Int, x: Int, y: Int, w: Int, h: Int) {
        val d = clip(x, y, w, h) ?: return
        val s = clip(sx + (d.x - x), sy + (d.y - y), d.w, d.h) ?: return
        val cw = minOf(d.w, s.w)
        val ch = minOf(d.h, s.h)
        val p = pixels
        val stride = width
        if (s.y < d.y) {
            for (row in ch - 1 downTo 0) System.arraycopy(p, (s.y + row) * stride + s.x, p, (d.y + row) * stride + d.x, cw)
        } else {
            for (row in 0 until ch) System.arraycopy(p, (s.y + row) * stride + s.x, p, (d.y + row) * stride + d.x, cw)
        }
    }

    fun markDirty(x: Int, y: Int, w: Int, h: Int) {
        val c = clip(x, y, w, h) ?: return
        if (dirty.size >= MAX_DIRTY) {
            val all = dirty.reduce(Rect::union).union(c)
            dirty.clear()
            dirty += all
        } else {
            dirty += c
        }
    }

    /** 取走并清空本轮的脏矩形。调用方应持有 [lock]。 */
    fun takeDirty(): List<Rect> {
        if (dirty.isEmpty()) return emptyList()
        val out = ArrayList(dirty)
        dirty.clear()
        return out
    }

    fun pixel(x: Int, y: Int): Int = pixels[y * width + x]

    companion object {
        const val MAX_DIRTY = 64
    }
}
