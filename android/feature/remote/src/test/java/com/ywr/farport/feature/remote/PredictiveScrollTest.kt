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

    // ---------------- 上下限与条带 ----------------

    @Test
    fun limitsUseOffscreenPixelsFirstThenTwentyPercentStrip() {
        // 适应：画面正好占满屏高（1080 远端行 × 1.0 = 1080）→ 上下都只能空出 20% = 216
        var (lo, hi) = PredictiveScroll.limits(0f, 1080, 1f, 1080f)
        assertEquals(216f, hi, 1e-3f)
        assertEquals(-216f, lo, 1e-3f)
        assertEquals(216f, PredictiveScroll.stripPx(0f, 1080, 1f, 1080f, 216f), 1e-3f)
        // 适应、上下留黑边（缩放 0.88，画面高 950，从 65 开始）：条带按可见高度算，换算回远端像素
        PredictiveScroll.limits(65f, 1080, 0.88f, 1080f).let { (l, h) -> lo = l; hi = h }
        assertEquals(0.2f * 950.4f / 0.88f, hi, 0.5f)
        // 放大 2 倍、上面还有 300 屏幕像素在屏外：先用掉这 300（远端 150 行）不露条带，再加 20%
        PredictiveScroll.limits(-300f, 1080, 2f, 1080f).let { (l, h) -> lo = l; hi = h }
        assertEquals((300f + 216f) / 2f, hi, 1e-3f)
        assertEquals(0f, PredictiveScroll.stripPx(-300f, 1080, 2f, 1080f, 300f), 1e-3f)
        assertEquals(216f, PredictiveScroll.stripPx(-300f, 1080, 2f, 1080f, hi * 2f), 1e-3f)
        // 下面屏外有 1080·2 - 300 - 1080 = 780 屏幕像素：往上滚先用这 780，再加 20%
        assertEquals(-(780f + 216f) / 2f, lo, 1e-3f)
        // 平移不超过上下限 → 条带不超过 20%（不露白：条带由上一帧填上）
        for (shift in listOf(-216f, -100f, 0f, 50f, 216f)) assertTrue(PredictiveScroll.stripPx(0f, 1080, 1f, 1080f, shift) <= 216f + 1e-3f)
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
        val limits = PredictiveScroll.limits(0f, 1080, 1f, 1080f)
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
