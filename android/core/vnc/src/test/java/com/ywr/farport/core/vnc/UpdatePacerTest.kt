package com.ywr.farport.core.vnc

import com.ywr.farport.core.vnc.UpdatePacer.Companion.FLUSH_MS
import com.ywr.farport.core.vnc.UpdatePacer.Companion.MAX_BEAT_MS
import com.ywr.farport.core.vnc.UpdatePacer.Companion.MIN_BEAT_MS
import com.ywr.farport.core.vnc.UpdatePacer.Companion.PAUSED_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [UpdatePacer] 的状态机：请求在飞、收到更新、无变化、超时重发、输入 flush、空闲心跳降频、后台、帧率上限。 */
class UpdatePacerTest {
    private val p = UpdatePacer()

    /** 按 [UpdatePacer.waitMs] 推进时钟、到点就「发」，直到 [until]；返回发出的时刻。 */
    private fun run(from: Long, until: Long, minInterval: Long = 0, paused: Boolean = false): List<Long> {
        val sent = mutableListOf<Long>()
        var t = from
        while (t <= until) {
            val w = p.waitMs(t, minInterval, paused)
            if (w == 0L) {
                p.onSent(t)
                sent += t
            } else {
                t += w
            }
        }
        return sent
    }

    @Test
    fun inFlightRequestIsNotDuplicatedBeforeHeartbeat() {
        p.onSent(0)
        assertTrue(p.inFlight)
        for (t in 0 until MIN_BEAT_MS) assertTrue("t=$t 不该再发", p.waitMs(t, 0, false) > 0)
        assertEquals(0L, p.waitMs(MIN_BEAT_MS, 0, false))
        assertEquals(1, p.unanswered)
    }

    @Test
    fun updateSendsNextImmediately() {
        p.onSent(0)
        p.onUpdate(40, changed = true)
        assertFalse(p.inFlight)
        assertEquals(0, p.unanswered)
        assertEquals(0L, p.waitMs(40, 0, false))
    }

    @Test
    fun frameRateCapSpacesRequestsFromLastSend() {
        p.onSent(0)
        p.onUpdate(10, changed = true)
        assertEquals(23L, p.waitMs(10, 33, false))
        assertEquals(0L, p.waitMs(33, 33, false))
    }

    @Test
    fun unchangedReplyWaitsAHeartbeat() {
        // 有的服务端对增量请求立刻回空更新：不能变成 RTT 速度的忙等
        p.onSent(0)
        p.onUpdate(5, changed = false)
        val w = p.waitMs(5, 0, false)
        assertTrue("空更新之后等 $w ms", w >= MIN_BEAT_MS)
        assertEquals(p.beatMs, w)
        // 期间有输入：立刻要
        p.onInput(30)
        assertEquals(0L, p.waitMs(30, 0, false))
    }

    @Test
    fun timeoutResendsAndHeartbeatBacksOffWhenIdle() {
        // 服务端没变化就不回（也不挂着）：心跳 250 → 500 → 750 → 750 …
        val sent = run(0, 4000)
        val gaps = sent.zipWithNext { a, b -> b - a }
        assertEquals(listOf(MIN_BEAT_MS, 2 * MIN_BEAT_MS, MAX_BEAT_MS, MAX_BEAT_MS), gaps.take(4))
        assertTrue("静止时最长间隔不超过 $MAX_BEAT_MS：$gaps", gaps.all { it <= MAX_BEAT_MS })
        assertEquals(sent.size - 1, p.resends)
    }

    @Test
    fun changeOrInputRestoresFastestHeartbeat() {
        run(0, 3000)
        assertEquals(MAX_BEAT_MS, p.beatMs)
        p.onUpdate(3001, changed = true)
        assertEquals(MIN_BEAT_MS, p.beatMs)
        run(3001, 6000)
        assertEquals(MAX_BEAT_MS, p.beatMs)
        p.onInput(6001)
        assertEquals(MIN_BEAT_MS, p.beatMs)
    }

    @Test
    fun heartbeatStaysFastShortlyAfterInput() {
        p.onInput(0)
        val sent = run(0, 1400)
        assertTrue(sent.zipWithNext { a, b -> b - a }.all { it == MIN_BEAT_MS })
        // 输入过去 1.5 秒之后才开始放慢
        val later = run(1401, 4000).zipWithNext { a, b -> b - a }
        assertEquals(MAX_BEAT_MS, later.last())
    }

    @Test
    fun inputFlushesStaleRequestImmediately() {
        p.onSent(0)
        run(1, 3000) // 心跳退到最慢，在途请求是很久以前发的
        val before = p.resends
        p.onInput(3100)
        // 在途请求早于输入、也早就过了 FLUSH_MS：立刻补发
        assertEquals(0L, p.waitMs(3100, 0, false))
        p.onSent(3100)
        assertEquals(before + 1, p.resends)
    }

    @Test
    fun inputGivesFreshInFlightRequestFlushWindow() {
        p.onSent(1000)
        p.onInput(1010)
        // 刚发的请求给它 FLUSH_MS 回来
        assertEquals(FLUSH_MS - 10, p.waitMs(1010, 0, false))
        // 它回来了：马上要下一个（等它回来立刻再发）
        p.onUpdate(1050, changed = true)
        assertEquals(0L, p.waitMs(1050, 0, false))
    }

    @Test
    fun inputBurstDoesNotStackRequests() {
        p.onSent(0)
        run(1, 3000)
        // 60 ms 里 30 条输入（拖动）：只补发一次，之后的输入等这一个的 FLUSH_MS
        val sent = mutableListOf<Long>()
        for (t in 3100L..3160L step 2) {
            p.onInput(t)
            if (p.waitMs(t, 0, false) == 0L) {
                p.onSent(t)
                sent += t
            }
        }
        assertEquals(listOf(3100L), sent)
        // 输入还在继续而补发的那个没回：下一次最早在 FLUSH_MS 之后
        assertEquals(3100 + FLUSH_MS - 3160, p.waitMs(3160, 0, false))
    }

    @Test
    fun noInputAfterRequestMeansNoFlush() {
        p.onInput(0)
        p.onSent(0) // 请求排在输入之后（同一毫秒）
        assertEquals(MIN_BEAT_MS, p.waitMs(0, 0, false))
    }

    @Test
    fun pausedRequestsOncePerSecond() {
        p.onSent(0)
        p.onUpdate(10, changed = true)
        assertEquals(PAUSED_MS, p.waitMs(0, 0, true))
        p.onSent(PAUSED_MS)
        p.onInput(PAUSED_MS + 5)
        // 后台不做输入 flush，在途也按每秒一次
        assertEquals(PAUSED_MS - 5, p.waitMs(PAUSED_MS + 5, 0, true))
    }

    @Test
    fun flushWindowFollowsReplyTime() {
        // Mac 滚动时一帧 200 ms：窗口放宽到 1.5 倍（上限一个最快心跳），不在它编码时补发
        var t = 0L
        repeat(8) {
            p.onSent(t)
            t += 200
            p.onUpdate(t, changed = true)
        }
        assertEquals(200L, p.replyMs)
        assertEquals(MIN_BEAT_MS, p.flushMs)
        p.onSent(t)
        p.onInput(t + 10)
        assertEquals(MIN_BEAT_MS - 10, p.waitMs(t + 10, 0, false))
        // 回答很快的服务端：窗口回到下限
        repeat(20) {
            p.onUpdate(t + 5, changed = true)
            t += 5
            p.onSent(t)
        }
        assertEquals(FLUSH_MS, p.flushMs)
        // 在途请求早就过了窗口：输入立即补发（点击后的 ≤ 200 ms 靠这个）
        p.onInput(t + 1000)
        assertEquals(0L, p.waitMs(t + 1000, 0, false))
    }

    @Test
    fun ambiguousRepliesDoNotSkewReplyTime() {
        p.onSent(0)
        p.onSent(250) // 补发过：不知道回答对应哪个
        p.onUpdate(260, changed = true)
        assertEquals(0L, p.replyMs)
    }
}
