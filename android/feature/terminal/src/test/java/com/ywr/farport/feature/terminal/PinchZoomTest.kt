package com.ywr.farport.feature.terminal

import com.ywr.farport.feature.terminal.PinchZoom.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 终端上的两指手势：捏合比例 → 字号步进、上下界、与滚动的判定和互斥。
 * 坐标按 1 dp = 1 px 写（[PinchZoom] 的阈值是 dp），另有一条专门验证密度换算。
 */
class PinchZoomTest {
    private val p = PinchZoom(1f)

    /** 两指落在间距 100 处，原地张开到 124（刚好过捏合阈值）：之后的比例都从 124 起算。 */
    private fun startZoom(sp: Float, pinch: PinchZoom = p) {
        pinch.down(100f, 0f, 0f)
        assertEquals("进入捏合的那一下不动字号", 0, pinch.move(124f, 0f, 0f, sp))
        assertEquals(Mode.Zoom, pinch.mode)
        assertEquals(sp, pinch.fontSp, 0f)
    }

    /** 间距变成进入捏合时的 [ratio] 倍。 */
    private fun spread(ratio: Float, sp: Float = p.fontSp) = p.move(124f * ratio, 0f, 0f, sp)

    // ── 步进：和 A−/A+ 同一个函数 ──

    @Test fun `一步是 1 sp，钳在 8 到 28`() {
        assertEquals(14f, steppedFontSp(13f, 1), 0f)
        assertEquals(12f, steppedFontSp(13f, -1), 0f)
        assertEquals(28f, steppedFontSp(28f, 1), 0f)
        assertEquals(8f, steppedFontSp(8f, -1), 0f)
        assertEquals("不是整数的存量值：最后不足一步也到界为止", 28f, steppedFontSp(27.5f, 1), 0f)
        assertEquals(8f, MIN_FONT_SP, 0f)
        assertEquals(28f, MAX_FONT_SP, 0f)
    }

    // ── 捏合比例 → 步进 ──

    @Test fun `字号跟着间距的比例走，攒够一整步才动`() {
        startZoom(13f)
        assertEquals("13 × 1.05 = 13.65：不够一步", 0, spread(1.05f))
        assertEquals(13f, p.fontSp, 0f)
        assertEquals("13 × 1.08 = 14.04：走一步", PinchZoom.STEP, spread(1.08f))
        assertEquals(14f, p.fontSp, 0f)
        assertEquals("13 × 1.5 = 19.5：一下子到 19", PinchZoom.STEP, spread(1.5f))
        assertEquals(19f, p.fontSp, 0f)
        assertEquals("同一个位置再来一次事件：不重复报", 0, spread(1.5f))
    }

    @Test fun `捏合走出来的每一档都是 A+ 一下一下按出来的那些值`() {
        startZoom(13f)
        val seen = ArrayList<Float>()
        var ratio = 1f
        while (ratio < 2.3f) {
            ratio += 0.01f
            if (spread(ratio) and PinchZoom.STEP != 0) seen += p.fontSp
        }
        var sp = 13f
        val byButton = ArrayList<Float>()
        while (sp < MAX_FONT_SP) {
            sp = steppedFontSp(sp, 1)
            byButton += sp
        }
        assertEquals(byButton, seen)
    }

    @Test fun `往里捏是缩小`() {
        startZoom(13f)
        assertEquals("13 × 0.93 = 12.09：不够一步", 0, spread(0.93f))
        assertEquals(PinchZoom.STEP, spread(0.92f))
        assertEquals(12f, p.fontSp, 0f)
        spread(0.7f)
        assertEquals("13 × 0.7 = 9.1 → 10（往回也是攒够整步才走）", 10f, p.fontSp, 0f)
    }

    @Test fun `往回要退满一步才反向：停在两档之间抖不会来回跳`() {
        startZoom(13f)
        spread(1.08f)
        assertEquals(14f, p.fontSp, 0f)
        var changes = 0
        repeat(50) {
            // 在 13.4 ~ 14.6 之间来回抖
            if (spread(if (it % 2 == 0) 1.03f else 1.12f) != 0) changes++
        }
        assertEquals(0, changes)
        assertEquals(14f, p.fontSp, 0f)
        assertEquals("退到 13.0 才回到 13", PinchZoom.STEP, spread(1.0f))
        assertEquals(13f, p.fontSp, 0f)
    }

    // ── 上下界 ──

    @Test fun `张到再大也只到 28，顶到头只报一次`() {
        startZoom(13f)
        assertEquals(PinchZoom.STEP or PinchZoom.EDGE, spread(3f))
        assertEquals(28f, p.fontSp, 0f)
        assertEquals("还在往外：不再报", 0, spread(3.5f))
        assertEquals(0, spread(5f))
        assertEquals(28f, p.fontSp, 0f)
    }

    @Test fun `捏到再小也只到 8`() {
        startZoom(13f)
        assertEquals(PinchZoom.STEP or PinchZoom.EDGE, spread(0.2f))
        assertEquals(8f, p.fontSp, 0f)
        assertEquals(0, spread(0.1f))
        assertEquals(8f, p.fontSp, 0f)
    }

    @Test fun `本来就在上界还往外捏：字号不变，只报到头`() {
        startZoom(28f)
        assertEquals(PinchZoom.EDGE, spread(1.2f))
        assertEquals(28f, p.fontSp, 0f)
        assertEquals(0, spread(1.4f))
    }

    @Test fun `本来就在下界还往里捏：字号不变，只报到头`() {
        startZoom(8f)
        assertEquals(PinchZoom.EDGE, spread(0.8f))
        assertEquals(8f, p.fontSp, 0f)
        assertEquals(0, spread(0.6f))
    }

    @Test fun `顶到头以后往回捏马上有反应，不用先把多捏的那段退回来`() {
        startZoom(13f)
        spread(4f) // 13 × 4 = 52，远超 28
        assertEquals(28f, p.fontSp, 0f)
        // 从 4 倍处往回 4%：28 × 0.96 = 26.9 → 27
        assertEquals(PinchZoom.STEP, spread(4f * 0.96f))
        assertEquals(27f, p.fontSp, 0f)
    }

    @Test fun `离开上界再顶回去，会再报一次到头`() {
        startZoom(13f)
        spread(4f)
        spread(4f * 0.9f) // 28 × 0.9 = 25.2：往回也是攒够整步才走 → 26
        assertEquals(26f, p.fontSp, 0f)
        assertEquals(PinchZoom.STEP or PinchZoom.EDGE, spread(4f * 1.2f))
        assertEquals(28f, p.fontSp, 0f)
    }

    @Test fun `顶在上界上轻微抖动不会反复报到头`() {
        startZoom(13f)
        spread(4f)
        var edges = 0
        repeat(40) { if (spread(if (it % 2 == 0) 3.95f else 4.1f) and PinchZoom.EDGE != 0) edges++ }
        assertEquals(0, edges)
        assertEquals(28f, p.fontSp, 0f)
    }

    @Test fun `存量字号不是整数时也按整步走，到界为止`() {
        startZoom(26.5f)
        spread(1.04f) // 27.56
        assertEquals(27.5f, p.fontSp, 0f)
        spread(1.2f)
        assertEquals(28f, p.fontSp, 0f)
    }

    // ── 滚动还是捏合 ──

    @Test fun `间距变化不到 24 dp 不算捏合`() {
        p.down(100f, 0f, 0f)
        assertEquals(0, p.move(123f, 0f, 0f, 13f))
        assertEquals(Mode.Undecided, p.mode)
        assertFalse(p.consumes)
        p.move(124f, 0f, 0f, 13f)
        assertEquals(Mode.Zoom, p.mode)
        assertTrue(p.consumes)
    }

    @Test fun `往里捏 24 dp 同样算捏合`() {
        p.down(200f, 0f, 0f)
        p.move(176f, 0f, 0f, 13f)
        assertEquals(Mode.Zoom, p.mode)
    }

    @Test fun `一指不动、另一指拉开也是捏合（中点位移是间距变化的一半）`() {
        p.down(100f, 0f, 0f)
        p.move(130f, 0f, 15f, 13f)
        assertEquals(Mode.Zoom, p.mode)
    }

    @Test fun `双指平行滑动不触发字号变化`() {
        p.down(84f, 200f, 300f)
        var fired = 0
        // 两指一起往下滑 600 dp，间距有 ±12 dp 的自然漂移
        for (i in 1..120) {
            val drift = if (i % 2 == 0) 12f else -12f
            fired += p.move(84f + drift, 200f, 300f + i * 5f, 13f)
            assertFalse(p.consumes)
        }
        assertEquals(0, fired)
        assertEquals(Mode.Scroll, p.mode)
    }

    @Test fun `两指一快一慢地滑（间距变了 70 dp）仍然是滚动`() {
        // 上下排列的两根手指：一根走 270 dp，另一根只走 200 dp
        p.down(100f, 0f, 0f)
        var fired = 0
        for (i in 1..100) {
            val a = 2.7f * i
            val b = 100f + 2.0f * i
            fired += p.move(b - a, 0f, (a + b) / 2 - 50f, 13f)
        }
        assertEquals(0, fired)
        assertEquals(Mode.Scroll, p.mode)
    }

    @Test fun `横着平行滑也不是捏合`() {
        p.down(84f, 0f, 0f)
        for (i in 1..60) assertEquals(0, p.move(84f, i * 5f, 0f, 13f))
        assertEquals(Mode.Scroll, p.mode)
    }

    @Test fun `两指绕着转（间距不变）什么都不触发`() {
        p.down(120f, 100f, 100f)
        for (i in 1..60) assertEquals(0, p.move(120f, 100f, 100f, 13f))
        assertEquals(Mode.Undecided, p.mode)
        assertFalse(p.consumes)
    }

    // ── 互斥 ──

    @Test fun `判成滚动以后，间距再怎么变也不调字号，直到手指全部抬起`() {
        p.down(100f, 0f, 0f)
        p.move(100f, 0f, 30f, 13f)
        assertEquals(Mode.Scroll, p.mode)
        for (span in listOf(160f, 300f, 600f, 40f)) {
            assertEquals(0, p.move(span, 0f, 30f, 13f))
            assertEquals(Mode.Scroll, p.mode)
            assertFalse("滚动中不吃事件", p.consumes)
        }
        // 抬一根再落回来，仍是这一次手势
        p.pointers(1)
        assertEquals(0, p.move(400f, 0f, 30f, 13f))
        assertEquals(Mode.Scroll, p.mode)
        // 全部抬起后重新来过
        p.pointers(0)
        assertEquals(Mode.Idle, p.mode)
        startZoom(13f)
    }

    @Test fun `判成捏合以后，怎么移都不放行滚动，直到手指全部抬起`() {
        startZoom(13f)
        // 两指一起大幅平移：仍是捏合，事件照吃
        for (i in 1..50) {
            p.move(124f, 0f, i * 10f, 13f)
            assertEquals(Mode.Zoom, p.mode)
            assertTrue(p.consumes)
        }
        assertEquals("间距没变，字号没动", 13f, p.fontSp, 0f)
        // 抬一根：不再调字号，但剩下那根也不许滚动 / 点按
        p.pointers(1)
        assertEquals(Mode.Spent, p.mode)
        assertTrue(p.consumes)
        // 第二根又落回来：这次手势已经用完，不再调
        assertEquals(0, p.move(400f, 0f, 0f, 13f))
        assertEquals(13f, p.fontSp, 0f)
        assertTrue(p.consumes)
        p.pointers(0)
        assertEquals(Mode.Idle, p.mode)
        assertFalse(p.consumes)
    }

    @Test fun `第三根手指落下：不调字号`() {
        p.down(100f, 0f, 0f)
        p.pointers(3)
        assertEquals(Mode.Scroll, p.mode)
        assertEquals(0, p.move(300f, 0f, 0f, 13f))
        assertFalse(p.consumes)
    }

    @Test fun `捏合中落下第三根手指：停止调字号，仍不放行滚动`() {
        startZoom(13f)
        p.pointers(3)
        assertEquals(Mode.Spent, p.mode)
        assertTrue(p.consumes)
    }

    @Test fun `长按选择已经开始：再落一根手指也不判捏合`() {
        p.giveUp()
        p.down(100f, 0f, 0f)
        assertEquals(0, p.move(300f, 0f, 0f, 13f))
        assertEquals(Mode.Scroll, p.mode)
        assertFalse(p.consumes)
        p.pointers(0)
        assertEquals(Mode.Idle, p.mode)
    }

    @Test fun `捏合已经开始后不会被让出去`() {
        startZoom(13f)
        p.giveUp()
        assertEquals(Mode.Zoom, p.mode)
    }

    @Test fun `单指从头到尾不进入任何状态`() {
        p.pointers(1)
        assertEquals(Mode.Idle, p.mode)
        assertFalse(p.consumes)
        p.pointers(0)
        assertEquals(Mode.Idle, p.mode)
    }

    @Test fun `阈值按屏幕密度换算`() {
        val dense = PinchZoom(3f)
        dense.down(300f, 0f, 0f)
        dense.move(300f + 71f, 0f, 0f, 13f)
        assertEquals("71 px ≈ 23.7 dp：还不算", Mode.Undecided, dense.mode)
        dense.move(300f + 72f, 0f, 0f, 13f)
        assertEquals(Mode.Zoom, dense.mode)

        val dense2 = PinchZoom(3f)
        dense2.down(300f, 0f, 0f)
        dense2.move(300f, 0f, 71f, 13f)
        assertEquals(Mode.Undecided, dense2.mode)
        dense2.move(300f, 0f, 72f, 13f)
        assertEquals(Mode.Scroll, dense2.mode)
    }
}
