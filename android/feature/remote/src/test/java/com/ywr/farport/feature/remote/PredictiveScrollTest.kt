package com.ywr.farport.feature.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** 预测滚动：检测远端滚了多少（[ScrollShiftDetector] / [ScrollConfirmer]）+ 本地平移的记账（[PredictiveScroll]）。 */
class PredictiveScrollTest {

    // ---------------- 合成的「Mac 浏览器」画面 ----------------

    /** 屏幕上的几列：顶部 [header] 行是固定的工具栏，下面是滚到 [scroll] 的长页面（行高 43、有文字的周期性列表，和 chrome://credits 一样；颜色只有四五种）。 */
    private fun screen(xs: IntArray, scroll: Int, h: Int = 1080, header: Int = 100): Array<IntArray> =
        Array(xs.size) { c -> IntArray(h) { y -> if (y < header) toolbar(xs[c], y) else page(xs[c], scroll + y - header) } }

    private fun toolbar(x: Int, y: Int): Int = if ((x / 7 + y / 5) % 4 == 0) 0xFF202020.toInt() else 0xFF3A3A3A.toInt()

    private fun page(x: Int, y: Int): Int {
        val line = Math.floorDiv(y, 43)
        val inLine = Math.floorMod(y, 43)
        val bg = if (line % 2 == 0) 0xFF2B2B2B.toInt() else 0xFF333333.toInt()
        if (inLine !in 12..30) return bg
        // 和真机低画质一样只有几种颜色：白字、灰字、链接蓝（同色像素在一列里会出现几十上百次）
        val h = hash(x / 3, line * 64 + inLine)
        return when (Math.floorMod(h, 7)) {
            0, 1 -> 0xFFFFFFFF.toInt()
            2 -> 0xFFA0A0A0.toInt()
            3 -> 0xFF7FA6FF.toInt()
            else -> bg
        }
    }

    private fun hash(a: Int, b: Int): Int {
        var v = a * 73856093 xor b * 19349663
        v = v xor (v ushr 13)
        v *= 0x5bd1e995
        return v xor (v ushr 15)
    }

    private val xs = ScrollConfirmer().columnsFor(600, 1920)

    // ---------------- 检测 ----------------

    @Test
    fun detectsScrollBothWaysIgnoringStaticToolbar() {
        for (s in listOf(1, 3, 40, 43, 44, 120, 380, -1, -43, -250)) {
            // 页面往下滚 k 像素 → 内容上移 k → 检测值（内容下移量）= -k
            assertEquals("scroll by $s", -s, ScrollShiftDetector.detect(screen(xs, 1000), screen(xs, 1000 + s), 600))
        }
    }

    @Test
    fun unchangedColumnsConfirmZero() {
        assertEquals(0, ScrollShiftDetector.detect(screen(xs, 500), screen(xs, 500), 600))
    }

    @Test
    fun animationOrRecolourIsNotMistakenForScroll() {
        val old = screen(xs, 500)
        // 整屏换了一套像素（视频 / 动画）
        val noise = Array(old.size) { c -> IntArray(old[c].size) { y -> 0xFF000000.toInt() or (hash(c, y * 7) and 0xFFFFFF) } }
        assertNull(ScrollShiftDetector.detect(old, noise, 600))
        // 换画质后整屏重发：每个像素都差一点点（16 位 ↔ 32 位）
        val recolour = Array(old.size) { c -> IntArray(old[c].size) { y -> old[c][y] xor 0x00030103 } }
        assertNull(ScrollShiftDetector.detect(old, recolour, 600))
    }

    @Test
    fun shiftOutsideSearchRangeIsUnknownNotWrong() {
        val r = ScrollShiftDetector.detect(screen(xs, 0), screen(xs, 900), 300)
        assertTrue("r=$r", r == null)
    }

    // ---------------- 解码线程一侧 ----------------

    @Test
    fun confirmerOnlyWorksWhileArmedAndInsideEnvelope() {
        val c = ScrollConfirmer()
        val now = 1_000_000_000L
        c.columnX = 600
        var shown = screen(xs, 0)
        fun frame(scroll: Int, t: Long): Int? {
            val next = screen(xs, scroll)
            val r = c.onFrame(1920, 1080, t, { next }, { shown })
            shown = next
            return r
        }
        // 没 armed：只缓存，不确认
        assertNull(frame(0, now))
        // armed，范围 [-100, 0]（发了 100 像素「内容向上」）：远端滚了 60 → 确认 -60
        c.armedUntilNanos = now + 3_000_000_000L
        c.envLo = -100
        c.envHi = 0
        assertEquals(-60, frame(60, now + 1))
        assertEquals(-60L, c.confirmed)
        // 超出范围（误检 / 别的东西在动）：不认
        assertNull(frame(400, now + 2))
        assertEquals(-60L, c.confirmed)
        // 过了 armed 时间：不再检测
        assertNull(frame(420, now + 4_000_000_000L))
        assertEquals(-60L, c.confirmed)
    }

    @Test
    fun confirmerResamplesOldColumnsWhenTheWheelPointMoves() {
        val c = ScrollConfirmer()
        c.columnX = 300
        c.envLo = -500
        c.envHi = 500
        val xs300 = c.columnsFor(300, 1920)
        // 还没 armed：只缓存这一帧的列，不取旧列
        c.onFrame(1920, 1080, 0, { screen(xs300, 0) }, { error("不该取旧列") })
        c.armedUntilNanos = Long.MAX_VALUE
        // 落点换到 900：缓存的列不对，必须从上一帧（显示位图）重取
        c.columnX = 900
        val xs900 = c.columnsFor(900, 1920)
        var resampled = false
        val r = c.onFrame(1920, 1080, 1, { screen(xs900, 25) }, { cols -> resampled = true; assertTrue(cols.contentEquals(xs900)); screen(xs900, 0) })
        assertTrue(resampled)
        assertEquals(-25, r)
    }

    // ---------------- 主线程记账 ----------------

    private val wide = -10_000f to 10_000f

    @Test
    fun serverFrameReplacesLocalShiftNeverDoubles() {
        val p = PredictiveScroll()
        var confirmed = 0L
        p.onSent(100, 0, confirmed)
        assertEquals(100f, p.shift(confirmed, 1, wide.first, wide.second))
        // 帧到了、里面已经滚了 100：本地平移归零，显示位置 = 帧里的 100，而不是 200
        confirmed = 100
        val d = p.shift(confirmed, 200, wide.first, wide.second)
        assertEquals(0f, d)
        assertEquals(100f, confirmed + d)
        assertEquals(0L, p.unconfirmed(confirmed))
    }

    /** 帧迟到、分几次确认、确认时我们又发了新的：显示位置始终等于手指要的位置（不跳、不回弹），最后平移归零。 */
    @Test
    fun lateAndSplitConfirmationsKeepTheDisplayContinuous() {
        val p = PredictiveScroll()
        var confirmed = 0L
        var t = 0L
        val sends = listOf(30, 40, 50, 60, 70, 80, 70)
        val confirms = mapOf(3 to 70L, 5 to 110L, 6 to 0L, 8 to 220L)
        var i = 0
        for (step in 0..10) {
            if (i < sends.size) p.onSent(sends[i++].toLong(), t, confirmed)
            confirms[step]?.let { confirmed += it }
            val d = p.shift(confirmed, t, wide.first, wide.second)
            assertEquals("step $step", p.sent.toFloat(), confirmed + d, 1e-3f)
            t += 16
        }
        assertEquals(400L, p.sent)
        confirmed = 400
        assertEquals(0f, p.shift(confirmed, t, wide.first, wide.second))
    }

    @Test
    fun reverseFingerFirstCancelsPending() {
        val p = PredictiveScroll()
        var confirmed = 0L
        p.onSent(100, 0, confirmed)
        p.onSent(-60, 10, confirmed)
        assertEquals(40f, p.shift(confirmed, 11, wide.first, wide.second))
        confirmed = 100 // 远端先滚完了前 100
        assertEquals(-60f, p.shift(confirmed, 100, wide.first, wide.second)) // 显示仍在 40
        confirmed = 40 // 再滚回 60
        assertEquals(0f, p.shift(confirmed, 200, wide.first, wide.second))
        // 远端可能落到的范围覆盖了来回两段（0 → 100 → 40）
        assertEquals(0L, p.envLo)
        assertEquals(100L, p.envHi)
    }

    @Test
    fun localShiftStopsAtTheStripLimitButWheelAccountingContinues() {
        val p = PredictiveScroll()
        var confirmed = 0L
        p.onSent(300, 0, confirmed)
        assertEquals(50f, p.shift(confirmed, 1, -50f, 50f)) // 上限 50：不再平移
        assertEquals(300L, p.unconfirmed(confirmed)) // 但账还记着（滚轮照发）
        p.onSent(-30, 2, confirmed) // 反向：先抵消超出上限的那部分
        assertEquals(50f, p.shift(confirmed, 3, -50f, 50f))
        p.onSent(-240, 4, confirmed) // 抵到上限以内才开始往回走
        assertEquals(30f, p.shift(confirmed, 5, -50f, 50f))
        confirmed = 30
        assertEquals(0f, p.shift(confirmed, 300, -50f, 50f))
    }

    @Test
    fun serverThatNeverScrollsFadesBackAndLateConfirmationIsAbsorbed() {
        val p = PredictiveScroll(settleMs = 600, fadeMs = 120)
        var confirmed = 0L
        p.onSent(80, 0, confirmed)
        assertEquals(80f, p.shift(confirmed, 100, wide.first, wide.second))
        assertEquals(500L, p.settleCheckInMs(confirmed, 100))
        // 600 ms 没动静（页顶 / 页底）：认账，平移在 120 ms 内淡回 0，单调不反向
        var last = p.shift(confirmed, 600, wide.first, wide.second)
        assertEquals(80f, last, 1e-3f)
        assertTrue(p.fading(601))
        for (t in 610L..730L step 10) {
            val d = p.shift(confirmed, t, wide.first, wide.second)
            assertTrue("t=$t d=$d last=$last", d <= last && d >= 0f)
            last = d
        }
        assertEquals(0f, p.shift(confirmed, 800, wide.first, wide.second))
        assertFalse(p.fading(800))
        // 认账之后远端又把这 80 滚出来了（迟到）：先抵掉认账，不会出现 -80 的反向平移
        confirmed = 80
        assertEquals(0f, p.shift(confirmed, 900, wide.first, wide.second))
        assertEquals(0L, p.unconfirmed(confirmed))
    }

    /**
     * 开关关着（或远端不支持）时画布从不调 onSent；以及「别人滚的」（外接鼠标、页面自己动）被确认进来：
     * 平移恒为 0，不会凭空出现反向平移把远端真实的滚动拽回去。
     */
    @Test
    fun withoutSendsThereIsNeverAShift() {
        val p = PredictiveScroll()
        for ((t, confirmed) in listOf(0L to 0L, 100L to 40L, 700L to -300L, 2000L to 900L)) {
            assertEquals(0f, p.shift(confirmed, t, -500f, 500f))
            assertFalse(p.fading(t))
        }
        // 确认量在动但从没发过：都算「别人滚的」，账上没有未确认量，也不用排认账检查
        assertEquals(0L, p.unconfirmed(900L))
        assertNull(p.settleCheckInMs(900L, 2000L))
        // 之后自己再发：从远端当前位置起算，照常平移、照常归零
        p.onSent(50, 2100, 900L)
        assertEquals(50f, p.shift(900L, 2100, -500f, 500f))
        assertEquals(0f, p.shift(950L, 2300, -500f, 500f))
    }

    @Test
    fun resetAlignsToTheSnapshot() {
        val p = PredictiveScroll()
        p.onSent(500, 0, 0)
        p.reset(1234)
        assertEquals(0f, p.shift(1234, 10, wide.first, wide.second))
        assertEquals(0L, p.unconfirmed(1234))
    }

    // ---------------- 开关、上下限与合成 ----------------

    @Test
    fun bothSwitchesDefaultOff() {
        assertFalse("预测滚动默认关", PredictiveScroll.DEFAULT_ENABLED)
        assertFalse("允许用上一帧填充默认关", PredictiveScroll.DEFAULT_STALE_FILL)
        assertFalse(PredictiveScroll.active(PredictiveScroll.DEFAULT_ENABLED, wheelKnown = true, mode = ZoomMode.OneToOne))
    }

    /** 横屏手机 2400×1080 看远端 [cw]×[ch]，按 [setup] 摆好视口。 */
    private fun viewport(cw: Int = 1920, ch: Int = 1080, setup: Viewport.() -> Unit = {}) =
        Viewport().apply {
            setView(2400f, 1080f)
            setContent(cw, ch)
            setup()
        }

    /**
     * 画布每一帧做的事（[RemoteCanvasView] 里的 predicting / predictSent / predictedShift 照搬）：
     * 开关 + 缩放模式决定开不开，开着才记账、才按上下限取平移。返回每一帧的 (平移屏幕像素, 未确认量)。
     */
    private fun runGesture(v: Viewport, enabled: Boolean, staleFill: Boolean, sends: List<Long>, confirms: Map<Int, Long> = emptyMap()): List<Pair<Float, Long>> {
        val p = PredictiveScroll()
        val on = PredictiveScroll.active(enabled, wheelKnown = true, mode = v.mode)
        val (lo, hi) = PredictiveScroll.limits(v.offsetY, v.contentH, v.scale, v.viewH, staleFill)
        var confirmed = 0L
        val out = ArrayList<Pair<Float, Long>>()
        for ((i, px) in sends.withIndex()) {
            val t = i * 16L
            if (on) p.onSent(px, t, confirmed)
            confirms[i]?.let { confirmed += it }
            val d = if (on) p.shift(confirmed, t, lo, hi) else 0f
            out += d * v.scale to p.unconfirmed(confirmed)
        }
        return out
    }

    /** 适应模式没有屏幕外内容：不管两个开关怎么设，平移恒 0、账上的 pendingShift（未确认量）也恒 0。 */
    @Test
    fun fitModeNeverShiftsWhateverTheSwitches() {
        val swipe = List(60) { if (it < 30) -40L else 25L } // 先往上快滑、再往回
        for (geometry in listOf(viewport(), viewport(1920, 1200), viewport(1280, 1024))) { // 正好占满屏高 / 上下留黑边 / 左右留黑边
            assertEquals(ZoomMode.Fit, geometry.mode)
            for (enabled in listOf(false, true)) for (stale in listOf(false, true)) {
                assertFalse(PredictiveScroll.active(enabled, wheelKnown = true, mode = ZoomMode.Fit))
                for ((i, f) in runGesture(geometry, enabled, stale, swipe).withIndex()) {
                    assertEquals("enabled=$enabled stale=$stale 第 $i 帧平移", 0f, f.first, 0f)
                    assertEquals("enabled=$enabled stale=$stale 第 $i 帧 pendingShift", 0L, f.second)
                }
            }
            // 双保险：适应模式的几何本身也没有屏外内容，不允许上一帧填充时上下限就是 0
            val (lo, hi) = PredictiveScroll.limits(geometry.offsetY, geometry.contentH, geometry.scale, geometry.viewH, staleFill = false)
            assertEquals(0f, lo, 0f)
            assertEquals(0f, hi, 0f)
        }
    }

    /** 放大（1:1 / 双指放大 / 多显示器只看一块）：平移不超过位图在屏幕外的那部分，用完就停，不露条带。 */
    @Test
    fun zoomedShiftStaysWithinOffscreenContent() {
        val cases = listOf(
            "1:1 看 1920×1200" to viewport(1920, 1200) { setMode(ZoomMode.OneToOne) },  // 上下各 60 在屏外
            "放大 2× 靠上" to viewport { zoomBy(2f, 1200f, 0f) },                         // 上面 0、下面 1080 在屏外
            "放大 1.7× 中间" to viewport { zoomBy(1.7f, 1200f, 540f) },
            "放大 4× 靠下" to viewport { zoomBy(4f, 1200f, 1080f) },
        )
        for ((name, v) in cases) {
            assertTrue(name, PredictiveScroll.active(true, wheelKnown = true, mode = v.mode))
            val above = -v.offsetY                                 // 屏幕上方屏外内容（屏幕像素）
            val below = v.offsetY + v.contentH * v.scale - v.viewH  // 屏幕下方
            assertTrue(name, above >= 0f && below >= 0f)
            // 往一个方向连发 1500 远端像素（远端一帧都不认），再反向 3000
            val swipe = List(30) { 50L } + List(60) { -50L }
            var maxDown = 0f
            var maxUp = 0f
            for ((shift, _) in runGesture(v, enabled = true, staleFill = false, sends = swipe)) {
                assertTrue("$name: 平移 $shift 超出上方屏外 $above", shift <= above + 1e-2f)
                assertTrue("$name: 平移 $shift 超出下方屏外 $below", -shift <= below + 1e-2f)
                assertEquals("$name: 不露条带", 0f, PredictiveScroll.stripPx(v.offsetY, v.contentH, v.scale, v.viewH, shift), 1e-2f)
                maxDown = maxOf(maxDown, shift)
                maxUp = maxOf(maxUp, -shift)
            }
            // 屏外有多少就用多少（伸到头才停）
            assertEquals("$name 向下用满上方屏外", above, maxDown, 1e-2f)
            assertEquals("$name 向上用满下方屏外", below, maxUp, 1e-2f)
        }
    }

    @Test
    fun staleFillAddsAtMostTwentyPercentStrip() {
        // 适应几何（正好占满屏高）：只有允许上一帧填充时才有余量，上下各 20% = 216
        var (lo, hi) = PredictiveScroll.limits(0f, 1080, 1f, 1080f, staleFill = false)
        assertEquals(0f, lo, 0f)
        assertEquals(0f, hi, 0f)
        PredictiveScroll.limits(0f, 1080, 1f, 1080f, staleFill = true).let { (l, h) -> lo = l; hi = h }
        assertEquals(216f, hi, 1e-3f)
        assertEquals(-216f, lo, 1e-3f)
        // 放大 2 倍、上面 300 / 下面 780 屏幕像素在屏外：先用屏外，允许填充时再加 20%
        PredictiveScroll.limits(-300f, 1080, 2f, 1080f, staleFill = false).let { (l, h) -> lo = l; hi = h }
        assertEquals(300f / 2f, hi, 1e-3f)
        assertEquals(-780f / 2f, lo, 1e-3f)
        PredictiveScroll.limits(-300f, 1080, 2f, 1080f, staleFill = true).let { (l, h) -> lo = l; hi = h }
        assertEquals((300f + 216f) / 2f, hi, 1e-3f)
        assertEquals(-(780f + 216f) / 2f, lo, 1e-3f)
        assertEquals(0f, PredictiveScroll.stripPx(-300f, 1080, 2f, 1080f, 300f), 1e-3f)
        assertEquals(216f, PredictiveScroll.stripPx(-300f, 1080, 2f, 1080f, hi * 2f), 1e-3f)
    }

    /**
     * 合成帧：位图第 r 行的「像素」就是 r，按 [PredictiveScroll.bands]（画布同一份分层）逐个屏幕行合成，
     * 返回每个屏幕行显示的是位图第几行（−1 = 没画，底色）。
     */
    private fun compose(offsetY: Float, contentH: Int, scale: Float, viewH: Int, shift: Float, staleFill: Boolean): IntArray {
        val rows = IntArray(viewH) { -1 }
        PredictiveScroll.bands(offsetY, contentH, scale, viewH.toFloat(), shift, staleFill) { top, bottom, dy, _ ->
            for (y in 0 until viewH) {
                val c = y + 0.5f
                if (c < top || c >= bottom) continue
                val r = kotlin.math.floor((c - offsetY - dy) / scale).toInt()
                if (r in 0 until contentH) rows[y] = r
            }
        }
        return rows
    }

    /** 同一行位图在屏幕上出现在两处不相连的地方 = 重复内容。返回重复的行数。 */
    private fun duplicatedRows(rows: IntArray): Int {
        val runs = HashMap<Int, Int>() // 位图行 → 出现在几段
        var prev = Int.MIN_VALUE
        for (r in rows) {
            if (r >= 0 && r != prev) runs[r] = (runs[r] ?: 0) + 1
            prev = r
        }
        return runs.count { it.value > 1 }
    }

    /** 不允许上一帧填充时，不管平移多少（含超出上下限、淡出途中），合成帧里都没有任何重复的行。 */
    @Test
    fun noRepeatedPixelsWithoutStaleFill() {
        val geometries = listOf(
            Triple(0f, 1f, "适应 1:1"), Triple(65f, 0.88f, "适应留黑边"),
            Triple(-300f, 2f, "放大 2×"), Triple(-60f, 1f, "1:1 看 1200 高"), Triple(-500f, 1.7f, "放大 1.7×"),
        )
        for ((oy, s, name) in geometries) {
            val h = if (name.contains("1200")) 1200 else 1080
            for (shift in listOf(-900f, -400f, -216f, -61f, -1f, 0f, 1f, 37.5f, 216f, 400f, 900f)) {
                val rows = compose(oy, h, s, 1080, shift, staleFill = false)
                assertEquals("$name shift=$shift", 0, duplicatedRows(rows))
                // 显示的位图行自上而下单调不减：没有「往回跳」的地方
                val shown = rows.filter { it >= 0 }
                assertEquals("$name shift=$shift", shown.sorted(), shown)
            }
            // 合成真实一帧：平移 = 一次快滑在上下限内能取到的值，屏幕上每一行都有内容、且没有空条
            val (lo, hi) = PredictiveScroll.limits(oy, h, s, 1080f, staleFill = false)
            for (shift in listOf(lo * s, hi * s)) {
                val rows = compose(oy, h, s, 1080, shift, staleFill = false)
                val visTop = maxOf(oy, 0f).toInt()
                val visBottom = minOf(oy + h * s, 1080f).toInt()
                for (y in visTop until visBottom) assertTrue("$name shift=$shift y=$y 空着", rows[y] >= 0)
            }
        }
        // 对照：允许上一帧填充、平移伸出屏外时确实会出现重复（证明上面的断言能抓到它）
        assertTrue(duplicatedRows(compose(0f, 1080, 1f, 1080, 216f, staleFill = true)) >= 200)
        assertTrue(duplicatedRows(compose(-300f, 1080, 2f, 1080, -(780f + 216f), staleFill = true)) >= 40)
        // 允许填充但平移没伸出屏外：也没有重复
        assertEquals(0, duplicatedRows(compose(-300f, 1080, 2f, 1080, 300f, staleFill = true)))
    }

    // ---------------- 端到端仿真：手指 → 本地平移 → 远端迟到的帧 → 确认 ----------------

    /**
     * 慢滑 400 像素（2 秒、每 16 ms 一个事件），远端在收到后 250 ms 才画出、每 150 ms 出一帧；检测器跑真实算法。
     * 要求：显示位置始终 ≈ 手指要的位置、最终内容位移 = 400（不是 800）、帧到达时的校正量累计 ≤ 手指位移的 10%。
     */
    @Test
    fun simulatedSlowSwipeTracksFingerWithoutDoubleScroll() {
        val p = PredictiveScroll()
        val c = ScrollConfirmer()
        c.columnX = 600
        c.armedUntilNanos = Long.MAX_VALUE
        val latency = 250L
        val sentLog = ArrayList<Pair<Long, Long>>() // (时间, 累计)
        var shown = screen(xs, 0) // 远端的「显示位图」（页面滚动位置 0）
        var remoteScroll = 0L
        var nextFrameAt = 0L
        var correction = 0f
        var lastDisplay = 0f
        var lastSent = 0L
        // 放大 2 倍、下面还有 980 屏幕像素（远端 490 行）在屏外：400 像素的上滑全程有内容可平移
        val limits = PredictiveScroll.limits(-100f, 1080, 2f, 1080f, staleFill = false)
        var maxErr = 0f
        for (t in 0L..3000L) {
            if (t <= 2000 && t % 16 == 0L) {
                // 手指向上滑（内容向上 = 负）：400 像素 / 2000 ms
                val want = -(t * 400 / 2000)
                val px = want - p.sent
                if (px != 0L) {
                    p.onSent(px, t, c.confirmed)
                    c.envLo = p.envLo
                    c.envHi = p.envHi
                    sentLog += t to p.sent
                }
            }
            if (t >= nextFrameAt) {
                nextFrameAt = t + 150
                // 远端此刻已经执行了 latency 之前发的滚轮
                val target = sentLog.lastOrNull { it.first <= t - latency }?.second ?: 0L
                if (target != remoteScroll) {
                    remoteScroll = target
                    val next = screen(xs, (-remoteScroll).toInt())
                    c.onFrame(1920, 1080, t, { next }, { shown })
                    shown = next
                }
            }
            val d = p.shift(c.confirmed, t, limits.first, limits.second)
            val display = c.confirmed + d
            // 校正 = 显示位置的变化里，不是由这一刻新发的滚动带来的部分
            correction += abs((display - lastDisplay) - (p.sent - lastSent))
            lastDisplay = display
            lastSent = p.sent
            maxErr = maxOf(maxErr, abs(display - p.sent))
        }
        println("[predict-sim] 最终位移 ${c.confirmed}，显示偏离手指最大 $maxErr px，校正量累计 $correction px")
        assertEquals("最终内容位移", -400L, c.confirmed)
        assertEquals(0f, p.shift(c.confirmed, 3001, limits.first, limits.second))
        assertTrue("显示位置偏离手指 $maxErr", maxErr < 1f)
        assertTrue("校正量 $correction > 40", correction <= 40f)
    }

    /** 解码线程在做检测（慢）时，主线程的记账与取平移不等它：两边没有共享锁。 */
    @Test
    fun mainThreadNeverWaitsForFrameConfirmation() {
        val c = ScrollConfirmer()
        c.columnX = 600
        c.armedUntilNanos = Long.MAX_VALUE
        c.envLo = -1000
        c.envHi = 1000
        val inDetect = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = screen(xs, 0)
        c.onFrame(1920, 1080, 0, { first }, { first })
        val worker = Thread {
            c.onFrame(1920, 1080, 1, {
                inDetect.countDown()
                release.await(5, TimeUnit.SECONDS)
                screen(xs, 30)
            }, { first })
        }.apply { start() }
        assertTrue(inDetect.await(5, TimeUnit.SECONDS))
        val p = PredictiveScroll()
        val t0 = System.nanoTime()
        repeat(1000) {
            p.onSent(-1, it.toLong(), c.confirmed)
            c.envLo = p.envLo
            p.shift(c.confirmed, it.toLong(), -500f, 500f)
        }
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue("主线程 1000 次记账花了 $ms ms", ms < 200)
        release.countDown()
        worker.join(5000)
    }
}
