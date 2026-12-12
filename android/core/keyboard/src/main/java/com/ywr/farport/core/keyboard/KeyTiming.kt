package com.ywr.farport.core.keyboard

import kotlin.math.abs

/**
 * 时间与距离参数（README「修饰键与长按」那张表，改这里要同步改表）。
 */
object KeyTiming {
    /** 修饰键两次点击间隔不超过这么久算双击（锁存）。 */
    const val DOUBLE_TAP_MS = 300L

    /** 抬手后预览气泡再留这么久。 */
    const val PREVIEW_LINGER_MS = 60L

    /** 按住这么久弹出长按备选 / Newline 菜单。 */
    const val LONG_PRESS_MS = 300L

    /** 连发：按住这么久后开始，之后每 [REPEAT_INTERVAL_MS] 一次（20 次 / 秒）。 */
    const val REPEAT_DELAY_MS = 350L
    const val REPEAT_INTERVAL_MS = 50L

    /** 手指滑出键帽这么远（dp）连发就停——留一点余量，手指在键上轻微滑动不算滑出。 */
    const val REPEAT_SLOP_DP = 6f

    /** 符号行：横向滑过这么远（dp）算翻页；竖向先动了超过 [STRIP_VERTICAL_SLOP_DP] 就不算。 */
    const val STRIP_SWIPE_DP = 24f
    const val STRIP_VERTICAL_SLOP_DP = 12f

    /** 符号行：一甩的速度下限（dp/s），够快的话滑不到 [STRIP_SWIPE_DP] 也翻页。 */
    const val STRIP_FLING_DP_S = 300f

    /** 符号行：手指动了这么远（dp）就不再当点按（开始跟手）。 */
    const val STRIP_TOUCH_SLOP_DP = 8f
}

/** 长按连发的节奏：纯函数，界面那边按它起定时器。 */
object KeyRepeat {
    /**
     * 按住 [heldMs] 毫秒一共该发几次（含按下那一次）：
     * 按下立刻 1 次，[KeyTiming.REPEAT_DELAY_MS] 时第 2 次，之后每 [KeyTiming.REPEAT_INTERVAL_MS] 再 1 次。
     */
    fun count(heldMs: Long): Int = when {
        heldMs < 0 -> 0
        heldMs < KeyTiming.REPEAT_DELAY_MS -> 1
        else -> 2 + ((heldMs - KeyTiming.REPEAT_DELAY_MS) / KeyTiming.REPEAT_INTERVAL_MS).toInt()
    }

    /** 第 [n] 次（从 0 数，0 = 按下那一次）在按下后多少毫秒发。 */
    fun fireAt(n: Int): Long = if (n <= 0) 0 else KeyTiming.REPEAT_DELAY_MS + (n - 1) * KeyTiming.REPEAT_INTERVAL_MS

    /** 手指从按下的键 [slot] 滑到 ([x], [y])：还算按在键上吗（滑出即停）。 */
    fun stillOn(slot: Slot, x: Float, y: Float): Boolean =
        slot.distance2(x, y) <= KeyTiming.REPEAT_SLOP_DP * KeyTiming.REPEAT_SLOP_DP
}

/** 符号行的翻页判定（纯函数）。 */
object StripPager {
    enum class Gesture { Undecided, Swipe, NotSwipe }

    /**
     * 手指从落点移动了 ([dx], [dy])dp：这是不是一次翻页手势。
     * 竖向先超过 12dp → 不是（之后再怎么横滑也不翻页）；横向超过触摸余量且比竖向大 → 是。
     */
    fun classify(dx: Float, dy: Float): Gesture = when {
        abs(dy) > KeyTiming.STRIP_VERTICAL_SLOP_DP -> Gesture.NotSwipe
        abs(dx) > KeyTiming.STRIP_TOUCH_SLOP_DP && abs(dx) > abs(dy) -> Gesture.Swipe
        else -> Gesture.Undecided
    }

    /**
     * 抬手时翻到哪一页：横滑了 [dx]dp（向左为负 = 下一页）、抬手速度 [velocity]dp/s。
     * 一次最多翻一页（逐页吸附），到头不循环。
     */
    fun settle(page: Int, pages: Int, dx: Float, velocity: Float): Int {
        val step = when {
            dx <= -KeyTiming.STRIP_SWIPE_DP || (velocity <= -KeyTiming.STRIP_FLING_DP_S && dx < 0) -> 1
            dx >= KeyTiming.STRIP_SWIPE_DP || (velocity >= KeyTiming.STRIP_FLING_DP_S && dx > 0) -> -1
            else -> 0
        }
        return (page + step).coerceIn(0, pages - 1)
    }

    /** 点页码点那一条：点在某个点上去那一页；点在当前页的点上（或点偏了回到自己）就去下一页，最后一页回到第一页。 */
    fun tapped(page: Int, pages: Int, target: Int): Int = if (target == page) (page + 1) % pages else target

    /** 跟手时第 [page] 页的横向位移上限：两头再往外拖只给三分之一（橡皮筋），告诉用户到头了。 */
    fun dragOffset(page: Int, pages: Int, dx: Float): Float =
        if ((page == 0 && dx > 0) || (page == pages - 1 && dx < 0)) dx / 3 else dx
}
