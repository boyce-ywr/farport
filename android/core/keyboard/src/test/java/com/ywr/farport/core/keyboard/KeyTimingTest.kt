package com.ywr.farport.core.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 长按连发的节奏、符号行翻页的判定：README「修饰键与长按」表里的时间与距离。 */
class KeyTimingTest {
    @Test fun `时间参数与 README 的表一致`() {
        assertEquals(300L, KeyTiming.DOUBLE_TAP_MS)
        assertEquals(60L, KeyTiming.PREVIEW_LINGER_MS)
        assertEquals(300L, KeyTiming.LONG_PRESS_MS)
        assertEquals(350L, KeyTiming.REPEAT_DELAY_MS)
        assertEquals(50L, KeyTiming.REPEAT_INTERVAL_MS)
        assertEquals(24f, KeyTiming.STRIP_SWIPE_DP)
        assertEquals(12f, KeyTiming.STRIP_VERTICAL_SLOP_DP)
    }

    @Test fun `连发：按下立刻一次，350 ms 后开始，每 50 ms 一次`() {
        assertEquals(1, KeyRepeat.count(0))
        assertEquals(1, KeyRepeat.count(349))
        assertEquals(2, KeyRepeat.count(350))
        assertEquals(2, KeyRepeat.count(399))
        assertEquals(3, KeyRepeat.count(400))
        assertEquals(0L, KeyRepeat.fireAt(0))
        assertEquals(350L, KeyRepeat.fireAt(1))
        assertEquals(400L, KeyRepeat.fireAt(2))
        for (n in 0..40) assertEquals("第 $n 次", n + 1, KeyRepeat.count(KeyRepeat.fireAt(n)))
    }

    @Test fun `连发：按住 2 秒发 35 次（20 次每秒）`() {
        // 1 + (2000 − 350) / 50 向下取整 + 1 = 35
        assertEquals(35, KeyRepeat.count(2000))
        assertEquals(20, KeyRepeat.count(1350) - KeyRepeat.count(350) )
    }

    @Test fun `连发：手指滑出键帽即停，在键上轻微滑动不算`() {
        val left = PanelGeometry.layout(411.43f).keys.first { it.key.id == "left" }
        assertTrue(KeyRepeat.stillOn(left, left.centerX, left.y + 5))
        assertTrue("键帽外 5dp 以内还算", KeyRepeat.stillOn(left, left.right + 5, left.y + 5))
        assertFalse(KeyRepeat.stillOn(left, left.right + 7, left.y + 5))
        assertFalse(KeyRepeat.stillOn(left, left.centerX, left.y - 20))
    }

    @Test fun `符号行：横滑才是翻页手势，竖向先动了 12dp 不算`() {
        assertEquals(StripPager.Gesture.Undecided, StripPager.classify(5f, 2f))
        assertEquals(StripPager.Gesture.Swipe, StripPager.classify(-10f, 3f))
        assertEquals(StripPager.Gesture.Swipe, StripPager.classify(30f, 11f))
        assertEquals(StripPager.Gesture.NotSwipe, StripPager.classify(30f, 13f))
        assertEquals(StripPager.Gesture.NotSwipe, StripPager.classify(0f, -14f))
        assertEquals("斜着往上滑、横向还没超过竖向", StripPager.Gesture.Undecided, StripPager.classify(9f, 10f))
    }

    @Test fun `符号行：滑过 24dp 翻一页，向左是下一页，逐页吸附不循环`() {
        assertEquals(1, StripPager.settle(0, 3, -24f, 0f))
        assertEquals(0, StripPager.settle(0, 3, -23f, 0f))
        assertEquals(0, StripPager.settle(1, 3, 24f, 0f))
        assertEquals("一次只翻一页", 1, StripPager.settle(0, 3, -400f, -3000f))
        assertEquals("第一页往右滑：到头", 0, StripPager.settle(0, 3, 80f, 0f))
        assertEquals("最后一页往左滑：到头", 2, StripPager.settle(2, 3, -80f, 0f))
    }

    @Test fun `符号行：一甩也翻页，方向要和位移一致`() {
        assertEquals(2, StripPager.settle(1, 3, -10f, -400f))
        assertEquals(0, StripPager.settle(1, 3, 10f, 400f))
        assertEquals("慢慢滑了 10dp 松手：弹回去", 1, StripPager.settle(1, 3, -10f, -100f))
        assertEquals("往左滑了一点又往右甩：不翻", 1, StripPager.settle(1, 3, -10f, 400f))
    }

    @Test fun `符号行：点页码点去那一页，点当前页的点去下一页（最后一页回第一页）`() {
        assertEquals(2, StripPager.tapped(0, 3, 2))
        assertEquals(0, StripPager.tapped(1, 3, 0))
        assertEquals(1, StripPager.tapped(0, 3, 0))
        assertEquals(0, StripPager.tapped(2, 3, 2))
    }

    @Test fun `符号行：两头再往外拖只走三分之一`() {
        assertEquals(30f, StripPager.dragOffset(0, 3, 90f), 0f)
        assertEquals(-90f, StripPager.dragOffset(0, 3, -90f), 0f)
        assertEquals(-30f, StripPager.dragOffset(2, 3, -90f), 0f)
        assertEquals(90f, StripPager.dragOffset(1, 3, 90f), 0f)
    }
}
