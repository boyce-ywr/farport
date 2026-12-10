package com.ywr.farport.feature.remote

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

    /** macOS（一格 = 1 远端像素）：同样的手指位移 → 屏幕上同样的滚动量，与缩放无关；修复前 32 dp 一格只滚 1 像素。 */
    @Test
    fun appleWheelFollowsFinger() {
        val density = 2.625f
        for (scale in listOf(0.5f, 0.88f, 1f, 2f)) {
            val step = Gestures.wheelStepPx(1f, scale, density)
            val w = WheelAccumulator()
            var notches = 0
            repeat(40) { notches += w.add(10f, step) } // 手指向下 400 屏幕像素，分 40 次
            val onScreen = notches * 1f * scale // 远端滚 notches 像素，画到屏幕上乘缩放
            assertEquals("scale=$scale", 400f, onScreen, scale + 0.01f)
        }
        // 位移加倍，格数加倍（成正比）
        val step = Gestures.wheelStepPx(1f, 0.88f, density)
        val a = WheelAccumulator().add(300f, step)
        val b = WheelAccumulator().add(600f, step)
        assertEquals(a * 2f, b.toFloat(), 1f)
        // 不知道一格多少像素的服务端：沿用 32 dp 一格
        assertEquals(32f * density, Gestures.wheelStepPx(null, 0.88f, density), 1e-4f)
        assertEquals(12, WheelAccumulator().add(400f * density, Gestures.wheelStepPx(null, 1f, density)))
        // 缩得极小也有下限
        assertEquals(Gestures.MIN_STEP_PX, Gestures.wheelStepPx(1f, 0.01f, density), 1e-6f)
    }

    /** 滚动倍率：同样的手指位移，格数按倍率放大 / 缩小；越界钳到 0.5×–3×；工具条按档位循环。 */
    @Test
    fun scrollSpeedScalesNotchesAndCycles() {
        val density = 2.625f
        fun notches(speed: Float) = WheelAccumulator().add(400f, Gestures.wheelStepPx(1f, 1f, density, speed))
        assertEquals(400, notches(1f))
        assertEquals(200, notches(0.5f))
        assertEquals(1200, notches(3f))
        assertEquals(1200, notches(10f)) // 钳到 3×
        assertEquals(200, notches(0.1f)) // 钳到 0.5×
        assertEquals(25, WheelAccumulator().add(400f * density, Gestures.wheelStepPx(null, 1f, density, 2f))) // 按行滚的服务端也按倍率
        assertEquals(ScrollSpeed.DEFAULT, ScrollSpeed.clamp(Float.NaN))
        assertEquals(1.5f, ScrollSpeed.next(1f))
        assertEquals(0.5f, ScrollSpeed.next(3f))
        assertEquals(1f, ScrollSpeed.next(0.8f))
        var v = ScrollSpeed.DEFAULT
        val seen = mutableSetOf<Float>()
        repeat(ScrollSpeed.PRESETS.size) {
            v = ScrollSpeed.next(v)
            seen += v
        }
        assertEquals(ScrollSpeed.PRESETS.toSet(), seen)
    }

    @Test
    fun wheelPacerCapsBatchRate() {
        val p = WheelPacer(minIntervalMs = 17, maxPerBatch = 100)
        assertNull(p.take(0))
        p.add(5, 0)
        assertEquals(5 to 0, p.take(1000)) // 第一批立即发
        p.add(3, 0)
        assertEquals(16L, p.waitMs(1001))
        assertNull(p.take(1001)) // 不到 17 ms：攒着
        p.add(4, -2)
        assertEquals(7 to -2, p.take(1017)) // 到点一起发
        // 一秒里每毫秒都来一格：最多 60 批，一格不丢
        var batches = 0
        var total = 0
        for (t in 2000L until 3000L) {
            p.add(1, 0)
            p.take(t)?.let { batches++; total += it.first }
        }
        p.take(4000)?.let { total += it.first }
        assertTrue("batches=$batches", batches <= 60)
        assertEquals(1000, total)
        // 单批上限：多的留到下一批
        p.add(250, 0)
        assertEquals(100 to 0, p.take(5000))
        assertTrue(p.pending)
        p.clear()
        assertFalse(p.pending)
    }

    @Test
    fun mouseWheelOnApplePixelServer() {
        assertEquals(1, Gestures.mouseWheelNotches(1f, null))
        assertEquals(-1, Gestures.mouseWheelNotches(-0.2f, null))
        assertEquals(40, Gestures.mouseWheelNotches(1f, 1f))
        assertEquals(-80, Gestures.mouseWheelNotches(-2f, 1f))
        assertEquals(0, Gestures.mouseWheelNotches(0f, 1f))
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
