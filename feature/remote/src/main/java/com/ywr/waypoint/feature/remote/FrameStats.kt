package com.ywr.waypoint.feature.remote

/**
 * 出帧 / 丢帧统计。解码线程调 [onContent]（有新画面），画布在 onDraw 里调 [onDraw]。
 *
 * **丢帧**的口径：有新画面等着上屏时，本该出帧的 vsync 却没有出帧。新画面到达后的第一个 vsync 是正常出帧；
 * 再晚几个周期才画出来，晚了几个周期就算丢几帧。远端更新比屏幕刷新还快时被合并掉的画面不算丢帧
 * （那是刷新率上限，不是卡顿）。丢帧率 = 丢帧数 / (出帧数 + 丢帧数)。纯逻辑（时间由调用方给），单测覆盖。
 */
class FrameStats {
    private val lock = Any()
    private var pendingSince = NONE
    private var drawn = 0
    private var missed = 0
    private var totalDrawn = 0L
    private var totalMissed = 0L

    /** 屏幕刷新周期（纳秒）；画布按 Display 的刷新率设置。 */
    @Volatile var vsyncNanos = 16_666_667L

    fun onContent(nowNanos: Long = System.nanoTime()) {
        synchronized(lock) {
            if (pendingSince == NONE) pendingSince = nowNanos
        }
    }

    fun onDraw(nowNanos: Long = System.nanoTime()) {
        synchronized(lock) {
            val since = pendingSince
            if (since == NONE) return
            pendingSince = NONE
            drawn++
            totalDrawn++
            val periods = (nowNanos - since).toDouble() / vsyncNanos
            // 到达后 ≤ 2 个周期内画出来都算准时（到达时刻在周期中间、渲染本身也要一个周期）
            val late = if (periods > 2.0) kotlin.math.ceil(periods - 2.0).toInt() else 0
            missed += late
            totalMissed += late
        }
    }

    /** 取一个窗口的数据并清零：(出帧数, 丢帧数)。 */
    fun takeWindow(): Pair<Int, Int> = synchronized(lock) {
        val r = drawn to missed
        drawn = 0
        missed = 0
        r
    }

    /** 会话至今的丢帧率（测量报告用）。 */
    fun totalDropRate(): Float = synchronized(lock) {
        val all = totalDrawn + totalMissed
        if (all == 0L) 0f else totalMissed.toFloat() / all
    }

    fun totals(): Pair<Long, Long> = synchronized(lock) { totalDrawn to totalMissed }

    fun resetTotals() = synchronized(lock) {
        totalDrawn = 0
        totalMissed = 0
    }

    companion object {
        private const val NONE = Long.MIN_VALUE

        fun dropRate(drawn: Int, missed: Int): Float? = if (drawn + missed == 0) null else missed.toFloat() / (drawn + missed)
    }
}
