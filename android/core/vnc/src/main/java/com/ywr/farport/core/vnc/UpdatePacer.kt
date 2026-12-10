package com.ywr.farport.core.vnc

/**
 * 什么时候发下一个 FramebufferUpdateRequest（纯状态机：不碰网络、不读时钟，时间由调用方传入，单位毫秒）。
 *
 * - 平时同一时刻只有**一个**在途请求：收到更新就发下一个（受帧率上限约束）。
 * - 服务端可能不回：macOS 屏幕共享这类服务端只在收到请求那一刻有变化才回，没变化的增量请求不会挂起来等，
 *   之后远端再变也不会主动推。所以在途请求过了「心跳」还没回音就补发一个；心跳在没变化时从 [MIN_BEAT_MS]
 *   逐步退到 [MAX_BEAT_MS]，有输入 / 有变化立即回到最快。
 * - 有输入：没有在途请求就立即发；在途的请求是输入之前发的，给它一个「回来窗口」，不回就补发一个。
 *   窗口是最近「请求 → 有变化的回答」耗时的 1.5 倍，夹在 [FLUSH_MS]～[MIN_BEAT_MS]：Mac 滚动时一帧要编码 150～250 ms，
 *   不能在它编码的时候一直补发。连续的输入不会每条都补发：补发之后在途的请求已经在输入之后了。
 * - 回来的更新没有任何变化（有的服务端对增量请求立刻回空更新）：不立刻再要，隔一个心跳再要。
 */
class UpdatePacer {
    /** 有没有在途的请求（发了还没收到更新）。 */
    var inFlight = false
        private set

    /** 当前心跳间隔（毫秒）。 */
    var beatMs = MIN_BEAT_MS
        private set

    /** 在途请求没回音、被补发的次数（统计 / 测试用）。 */
    var resends = 0
        private set

    /** 上一次收到更新以来发出的请求数（> 1 说明补发过：可能还有一个回答在路上）。 */
    var unanswered = 0
        private set

    private var sentAt = NEVER
    private var answeredAt = NEVER
    private var inputAt = NEVER
    private var lastChanged = true

    /** 「请求 → 有变化的回答」耗时（EWMA，毫秒；0 = 还没量到）。 */
    var replyMs = 0L
        private set

    /** 输入之后，在途的旧请求最多再等多久。 */
    val flushMs: Long get() = (replyMs * 3 / 2).coerceIn(FLUSH_MS, MIN_BEAT_MS)

    /** 发出了一个请求。 */
    fun onSent(now: Long) {
        if (inFlight) {
            resends++
            // 心跳到点、且最近没有输入：说明远端一直没变，放慢
            beatMs = slower(now)
        }
        inFlight = true
        sentAt = now
        unanswered++
    }

    /** 收到一次画面更新（任何更新都当作回答了在途的请求）；[changed] = 画面真的变了。 */
    fun onUpdate(now: Long, changed: Boolean) {
        // 只有一个在途请求时，回答对应哪个请求是确定的
        if (changed && inFlight && unanswered == 1) {
            val d = now - sentAt
            replyMs = if (replyMs == 0L) d.coerceAtLeast(1) else (replyMs * 3 + d) / 4
        }
        inFlight = false
        unanswered = 0
        answeredAt = now
        lastChanged = changed
        beatMs = if (changed) MIN_BEAT_MS else slower(now)
    }

    /** 本地有输入（键鼠、滚轮）。 */
    fun onInput(now: Long) {
        inputAt = now
        beatMs = MIN_BEAT_MS
    }

    /**
     * 还要等多少毫秒再发下一个请求（0 = 现在就发）。
     * [minIntervalMs]：两次请求的最小间隔（帧率上限）；[paused]：后台，每 [PAUSED_MS] 才要一次。
     */
    fun waitMs(now: Long, minIntervalMs: Long, paused: Boolean): Long {
        val beat = if (paused) PAUSED_MS else beatMs
        val at = if (inFlight) {
            var t = sentAt + beat
            if (!paused && inputAt > sentAt) t = minOf(t, maxOf(inputAt, sentAt + flushMs))
            t
        } else {
            var t = sentAt + if (paused) PAUSED_MS else minIntervalMs
            if (!lastChanged && inputAt < answeredAt) t = maxOf(t, answeredAt + beat)
            t
        }
        return (at - now).coerceAtLeast(0)
    }

    /** 最近没有输入时心跳翻倍（到 [MAX_BEAT_MS] 为止）；刚有过输入则保持最快。 */
    private fun slower(now: Long) = if (now - inputAt < ACTIVE_MS) MIN_BEAT_MS else minOf(beatMs * 2, MAX_BEAT_MS)

    companion object {
        const val MIN_BEAT_MS = 250L

        /** 静止时的心跳上限：远端自己的变化（时钟、别的窗口）最迟这么久之后被要回来。 */
        const val MAX_BEAT_MS = 750L

        /** 输入之后，在途的旧请求至少等这么久（[flushMs] 的下限）。 */
        const val FLUSH_MS = 100L

        /** 最后一次输入之后这么久之内心跳保持最快（点击后页面加载、动画还在变）。 */
        const val ACTIVE_MS = 1500L
        const val PAUSED_MS = 1000L
        private const val NEVER = Long.MIN_VALUE / 4
    }
}
