package com.ywr.farport.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 一帧画哪些行、画在哪（[firstVisibleRow] / [lastVisibleRow]）：用算出来的绘制矩形断言，不碰像素。
 *
 * [TerminalRenderer.draw] 把画布裁在内容区 `[0, height)` 里，所以真正落到屏幕上的是「行矩形 ∩ 内容区」。这里断言：
 * - 要画的每一行都和内容区有交集（没有整行落在内容区外的行）；
 * - 裁完之后的矩形一个像素都不出内容区，并且首尾相接正好铺满内容区（没有漏画的行）；
 * - 卷到非整行时首行的顶在内容区上方，裁完还剩下半截在内容区里——半行照常显示，只是不越界。
 *
 * 真 Canvas 上的像素断言在设备端：`src/androidTest/…/TerminalRendererClipTest`。
 */
class VisibleRowsTest {

    /** 行高（px）：25 / 40 / 87 是 420 dpi 靶机上 8 / 13 / 28 sp 的实测值，10 和 56 是另加的两档。 */
    private val cellHeights = floatArrayOf(10f, 25f, 40f, 56f, 87f)

    /** 内容区高度（px）：1939 / 1269 是靶机上软键盘收起 / 弹出的实测值；611 是一档矮的；1740 是 10 和 87 的整数倍。 */
    private val heights = intArrayOf(1939, 1269, 611, 1740)

    private val transcript = 400

    private fun scrolls(ch: Float, rows: Int): FloatArray {
        val max = transcript * ch
        return floatArrayOf(
            0f, 0.25f, 1f, floor(ch / 2), ch - 1, ch - 0.5f, ch, 3 * ch, 3 * ch + floor(ch / 3), 10.4f * ch,
            rows * ch, rows * ch + 1, max - floor(ch / 2), max - 1, max,
        )
    }

    private inline fun everyCase(block: (ch: Float, height: Int, rows: Int, scrollPx: Float) -> Unit) {
        for (ch in cellHeights) for (height in heights) {
            val rows = (height / ch).toInt() // 与 TerminalView 报给模拟器的行数同一个算法
            for (scrollPx in scrolls(ch, rows)) block(ch, height, rows, scrollPx)
        }
    }

    @Test fun everyDrawnRowIntersectsTheContentArea() = everyCase { ch, height, rows, scrollPx ->
        val first = firstVisibleRow(scrollPx, ch, transcript)
        val last = lastVisibleRow(scrollPx, height, ch, rows)
        assertTrue("至少画一行：ch=$ch h=$height sp=$scrollPx → $first..$last", first <= last)
        for (r in first..last) {
            val top = r * ch + scrollPx
            assertTrue("行 $r 整行在内容区上方：ch=$ch h=$height sp=$scrollPx", top + ch > 0f)
            assertTrue("行 $r 整行在内容区下方：ch=$ch h=$height sp=$scrollPx", top < height)
        }
    }

    @Test fun clippedRowRectsStayInsideAndTileTheContentArea() = everyCase { ch, height, rows, scrollPx ->
        val first = firstVisibleRow(scrollPx, ch, transcript)
        val last = lastVisibleRow(scrollPx, height, ch, rows)
        val what = "ch=$ch h=$height sp=$scrollPx rows=$first..$last"
        var cursor = -1f // 上一行裁完之后的底边
        for (r in first..last) {
            val top = max(r * ch + scrollPx, 0f)
            val bottom = min(r * ch + scrollPx + ch, height.toFloat())
            assertTrue("行 $r 裁完是空的：$what", bottom > top)
            assertTrue("行 $r 裁完还出了内容区：[$top, $bottom)：$what", top >= 0f && bottom <= height)
            if (cursor >= 0f) assertEquals("行 $r 与上一行之间有缝 / 重叠：$what", cursor, top, 0f)
            cursor = bottom
        }
        // 最上面：要么铺到内容区顶，要么已经是 scrollback 的第一行；最下面：要么铺到底，要么已经是屏幕最后一行
        val topEdge = max(first * ch + scrollPx, 0f)
        assertTrue("内容区顶上漏了一截：$what", topEdge == 0f || first == -transcript)
        assertTrue("内容区底下漏了一截：$what", cursor == height.toFloat() || last == rows - 1)
    }

    @Test fun partialTopRowIsDrawnAndItsLowerPartIsVisible() = everyCase { ch, height, rows, scrollPx ->
        val frac = scrollPx % ch
        if (frac == 0f) return@everyCase
        val first = firstVisibleRow(scrollPx, ch, transcript)
        val top = first * ch + scrollPx
        val what = "ch=$ch h=$height sp=$scrollPx first=$first top=$top"
        // 行号正是「卷了几整行再多一行」的那一行，没有被跳过
        assertEquals(what, -(floor(scrollPx / ch).toInt() + 1), first)
        // 顶在内容区上方：不裁的话这一截就画到状态条上了
        assertTrue("首行的顶应在内容区上方：$what", top < 0f)
        assertEquals("越界的那一截 = 行高 − 卷出来的零头：$what", ch - frac, -top, 0.01f)
        // 裁完剩下的在内容区里，高度就是卷出来的零头
        assertEquals("首行露在内容区里的高度：$what", frac, top + ch, 0.01f)
        assertTrue(what, top + ch > 0f && top + ch < ch)
    }

    @Test fun wholeRowScrollDrawsNoPartialRowAtTheTop() = everyCase { ch, height, rows, scrollPx ->
        if (scrollPx % ch != 0f) return@everyCase
        val first = firstVisibleRow(scrollPx, ch, transcript)
        assertEquals("ch=$ch h=$height sp=$scrollPx", 0f, first * ch + scrollPx, 0f)
    }

    @Test fun bottomRowIsNeverEntirelyBelowTheContentArea() {
        // 行高 40、内容区 1027、卷 20 px：行 r 的顶在 40 r + 20。行 25 的顶 1020 < 1027（露 7 px）→ 画；行 26 的顶 1060 → 不画
        assertEquals(25, lastVisibleRow(20f, 1027, 40f, rows = 100))
        // 屏幕只有 25 行：到最后一行 24 为止
        assertEquals(24, lastVisibleRow(20f, 1027, 40f, rows = 25))
        assertEquals(24, lastVisibleRow(0f, 1027, 40f, rows = 25))
        // 顶正好落在 height 上的那一行整行在内容区外，不画（旧算法 ceil 之后没减 1，会多画这一整行）
        assertEquals(24, lastVisibleRow(0f, 1000, 40f, rows = 100))
        assertEquals(22, lastVisibleRow(80f, 1000, 40f, rows = 100))
    }

    @Test fun firstRowStopsAtTheOldestScrollbackLine() {
        assertEquals(-400, firstVisibleRow(400 * 40f, 40f, 400))
        assertEquals(-400, firstVisibleRow(400 * 40f + 500f, 40f, 400)) // 卷过头（行数刚变少的那一帧）也不越过第一行
        assertEquals(0, firstVisibleRow(0f, 40f, 0))
        assertEquals(0, firstVisibleRow(0f, 40f, 400))
        assertEquals(-1, firstVisibleRow(1f, 40f, 400))
        assertEquals(-1, firstVisibleRow(40f, 40f, 400))
        assertEquals(-2, firstVisibleRow(41f, 40f, 400))
    }
}
