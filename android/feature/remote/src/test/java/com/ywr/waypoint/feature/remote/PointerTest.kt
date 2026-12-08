package com.ywr.waypoint.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerTest {
    @Test
    fun gainCurveIsFlatThenLinearThenCapped() {
        assertEquals(1f, TrackpadMath.gain(0f), 1e-6f)
        assertEquals(1f, TrackpadMath.gain(TrackpadMath.SLOW_DP_PER_MS), 1e-6f)
        val mid = (TrackpadMath.SLOW_DP_PER_MS + TrackpadMath.FAST_DP_PER_MS) / 2
        assertEquals((1f + TrackpadMath.MAX_GAIN) / 2, TrackpadMath.gain(mid), 1e-4f)
        assertEquals(TrackpadMath.MAX_GAIN, TrackpadMath.gain(TrackpadMath.FAST_DP_PER_MS), 1e-6f)
        assertEquals(TrackpadMath.MAX_GAIN, TrackpadMath.gain(50f), 1e-6f)
        // 单调不减
        var last = 0f
        for (i in 0..200) {
            val g = TrackpadMath.gain(i / 50f)
            assertTrue(g >= last)
            last = g
        }
    }

    @Test
    fun slowMoveIsOneToOneOnScreen() {
        // 适应模式缩到 0.5：手指慢慢走 10 px（density 2 → 5 dp / 100 ms = 0.05 dp/ms，不加速），远端走 20 px
        val (dx, dy) = TrackpadMath.delta(10f, -4f, 100f, density = 2f, scale = 0.5f)
        assertEquals(20f, dx, 1e-4f)
        assertEquals(-8f, dy, 1e-4f)
        // 1:1 时远端也走 10 px
        assertEquals(10f, TrackpadMath.delta(10f, 0f, 100f, 2f, 1f).first, 1e-4f)
        // 放大 2 倍：远端只走 5 px（屏幕上仍是 10 px）
        assertEquals(5f, TrackpadMath.delta(10f, 0f, 100f, 2f, 2f).first, 1e-4f)
    }

    @Test
    fun fastMoveAccelerates() {
        // 40 px / 10 ms，density 1 → 4 dp/ms：最大增益
        val (dx, _) = TrackpadMath.delta(40f, 0f, 10f, density = 1f, scale = 1f)
        assertEquals(40f * TrackpadMath.MAX_GAIN, dx, 1e-3f)
        // dt = 0（同一时刻两个事件）不除零，按慢速处理
        assertEquals(3f, TrackpadMath.delta(3f, 0f, 0f, 1f, 1f).first, 1e-6f)
    }

    @Test
    fun cursorStartsCenteredClampsAndRescales() {
        val c = TrackpadCursor()
        c.setBounds(1920, 1080)
        assertEquals(960, c.ix)
        assertEquals(540, c.iy)
        c.moveBy(-5000f, 99999f)
        assertEquals(0, c.ix)
        assertEquals(1079, c.iy)
        c.moveTo(960f, 540f)
        // 远端改分辨率：按比例保持相对位置
        c.setBounds(1280, 720)
        assertEquals(640, c.ix)
        assertEquals(360, c.iy)
        // 小数累积：慢速移动不被截断丢掉
        repeat(12) { c.moveBy(0.25f, 0f) }
        assertEquals(643, c.ix)
    }

    @Test
    fun directModeMapsThroughViewport() {
        // 直接触摸：屏幕点 → 远端像素就是视口换算（与触摸板模式对照）
        val v = Viewport().apply {
            setView(2400f, 1080f)
            setContent(1920, 1080)
        }
        // 横屏 2400×1080 放 1920×1080：适应 = 1:1，左右各留 240
        assertEquals(240f, v.offsetX, 1e-3f)
        assertEquals(0 to 0, v.contentPoint(240f, 0f))
        assertEquals(1919 to 1079, v.contentPoint(5000f, 5000f))
        assertEquals(0 to 0, v.contentPoint(0f, -10f))
    }

    @Test
    fun fitRectShowsOneMonitor() {
        val v = Viewport().apply {
            setView(1920f, 1080f)
            setContent(3840, 1080)
        }
        v.fitRect(1920, 0, 1920, 1080)
        assertEquals(1f, v.scale, 1e-4f)
        assertEquals(1920 to 0, v.contentPoint(0f, 0f))
        assertEquals(ZoomMode.Free, v.mode)
    }

    @Test
    fun wheelAccumulatorKeepsRemainderAndResetsOnReverse() {
        val w = WheelAccumulator(30f)
        assertEquals(0, w.add(20f))
        assertEquals(1, w.add(20f)) // 40 → 1 格，余 10
        assertEquals(2, w.add(55f)) // 65 → 2 格，余 5
        // 反向：先清掉余数，不用先「还债」
        assertEquals(-1, w.add(-31f))
        assertEquals(0, w.add(-10f))
    }

    @Test
    fun inertiaDecaysAndStops() {
        val s = ScrollInertia(timeConstantMs = 300f, stopPxPerMs = 0.05f, minStartPxPerMs = 0.3f)
        assertFalse(s.start(0.1f, 0.1f))
        assertFalse(s.active)
        assertTrue(s.start(0f, 2f))
        var total = 0f
        var steps = 0
        var last = Float.MAX_VALUE
        while (s.active && steps < 1000) {
            val (_, dy) = s.step(16f)
            assertTrue("每帧距离单调减小", dy <= last)
            last = dy
            total += dy
            steps++
        }
        assertFalse(s.active)
        // 理论总距离 v0·τ = 600 px（停止阈值截掉一点）
        assertTrue(total in 540f..600f)
        assertTrue(steps in 40..100)
    }

    @Test
    fun inertiaClampsHugeFlings() {
        val s = ScrollInertia(maxPxPerMs = 8f)
        s.start(0f, 100f)
        val (_, dy) = s.step(1f)
        assertTrue(dy <= 8f)
    }

    @Test
    fun velocityUsesRecentWindow() {
        val v = VelocityTracker2(windowMs = 80)
        v.add(0, 0f, 0f)
        v.add(500, 0f, 0f) // 停了很久
        v.add(516, 0f, 16f)
        v.add(532, 0f, 32f)
        val (vx, vy) = v.velocity()
        assertEquals(0f, vx, 1e-6f)
        // 只看最近 80 ms：(32 - 0) / (532 - 500)
        assertEquals(1f, vy, 1e-4f)
        v.clear()
        assertEquals(0f to 0f, v.velocity())
    }

    @Test
    fun threeFingerSwipeDirection() {
        assertNull(Gestures.swipe(10f, 10f, 50f))
        assertEquals(SwipeGesture.Up, Gestures.swipe(5f, -80f, 50f))
        assertEquals(SwipeGesture.Down, Gestures.swipe(-10f, 90f, 50f))
        assertEquals(SwipeGesture.Left, Gestures.swipe(-90f, 20f, 50f))
        assertEquals(SwipeGesture.Right, Gestures.swipe(70f, 0f, 50f))
        // 斜着划：方向不明确，不触发
        assertNull(Gestures.swipe(70f, 60f, 50f))
    }

    @Test
    fun mouseWheelNotches() {
        assertEquals(0, Gestures.mouseNotches(0f))
        assertEquals(1, Gestures.mouseNotches(0.1f))
        assertEquals(-1, Gestures.mouseNotches(-0.4f))
        assertEquals(3, Gestures.mouseNotches(3f))
        assertEquals(-2, Gestures.mouseNotches(-2.2f))
    }
}
