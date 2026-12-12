package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 长按备选气泡的摆放与滑动选择。 */
class AltPopupTest {
    private val w = 411.43f
    private val l = PanelGeometry.layout(w)
    private fun slot(id: String) = (l.strip + l.keys).first { it.key.id == id }

    @Test fun `每格最小 40 × 44，第一个在手指正上方，气泡在键帽上方 6dp`() {
        val s = slot("g")
        val p = AltPopup.layout(s, listOf(10f, 20f, 10f), anchor = 0, panelWidth = w)
        assertEquals(listOf(40f, 40f, 40f), p.cellW)
        assertEquals(s.centerX, p.cellX[0] + p.cellW[0] / 2, 0.01f)
        assertEquals(52f, p.height, 0f)
        assertEquals(s.y - 6f, p.y + p.height, 0.01f)
        assertEquals(4f * 2 + 40f * 3 + 2f * 2, p.width, 0.01f)
    }

    @Test fun `字多的格子加宽（文字加左右各 8）`() {
        val p = AltPopup.layout(slot("g"), listOf(70f, 10f), 0, w)
        assertEquals(listOf(86f, 40f), p.cellW)
    }

    @Test fun `贴着面板右边放不下时往里收，不出面板`() {
        val s = slot("$")
        val p = AltPopup.layout(s, listOf(40f, 40f, 20f, 20f), 0, w)
        assertTrue(p.x + p.width <= w - AltPopup.MARGIN + 0.01f)
        assertTrue(p.x >= AltPopup.MARGIN)
    }

    @Test fun `符号行上的键：气泡伸到面板上沿之外（盖住终端最下面两行）`() {
        val p = AltPopup.layout(slot("/"), listOf(20f, 30f, 20f, 20f), 0, w)
        assertTrue(p.y < 0f)
        assertEquals(-(6f + 52f - 5f), p.y, 0.01f)
    }

    @Test fun `不滑就是弹出时那一格；横滑超过 6dp 后按手指位置选，滑出两头停在头尾`() {
        val s = slot("/")
        val p = AltPopup.layout(s, listOf(20f, 30f, 20f, 20f), 0, w)
        val start = s.centerX
        assertEquals(0 to false, AltPopup.selection(p, 0, false, start, start + 5f))
        val second = p.cellX[1] + p.cellW[1] / 2
        assertEquals(1 to true, AltPopup.selection(p, 0, false, start, second))
        assertEquals(3 to true, AltPopup.selection(p, 1, true, start, w))
        assertEquals(0 to true, AltPopup.selection(p, 3, true, start, 0f))
        // 滑过之后回到起点附近也按位置算，不再锁在初始格
        assertEquals(0 to true, AltPopup.selection(p, 2, true, start, start + 1f))
    }

    @Test fun `Newline 菜单：弹出时选中的是当前方式那一格，而且那一格在手指上方`() {
        val s = slot("newline")
        val p = AltPopup.layout(s, listOf(40f, 62f, 52f, 31f), anchor = 2, panelWidth = w)
        // 靠左放不下时整体右移，但不滑的话选中的仍是 anchor
        assertEquals(2 to false, AltPopup.selection(p, 2, false, s.centerX, s.centerX + 2f))
        assertTrue(p.x >= AltPopup.MARGIN)
    }

    @Test fun `预览气泡 54 × 56，居中在键上方，贴边时往里收；组合键字多了加宽`() {
        val q = slot("q")
        val (x, y, pw) = AltPopup.preview(q, 13f, w)
        assertEquals(54f, pw, 0f)
        assertEquals(2f, x, 0.01f)
        assertEquals(q.y - 6f - 56f, y, 0.01f)
        val g = slot("g")
        assertEquals(g.centerX - 27f, AltPopup.preview(g, 13f, w).first, 0.01f)
        assertEquals(69f, AltPopup.preview(g, 53f, w).third, 0f)
    }
}
