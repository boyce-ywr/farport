package com.ywr.farport.feature.terminal

import android.view.KeyEvent
import kotlin.math.abs

/** 竖着拖（滚动手势）这会儿该变成什么。 */
enum class ScrollRoute {
    /** 正常屏、程序没要鼠标：翻我们自己的 scrollback，不向会话写任何字节。 */
    Scrollback,

    /** 程序要鼠标事件（不管在不在备用屏）：发滚轮，由程序自己滚。 */
    Wheel,

    /** 备用屏、程序没要鼠标（vim / less / htop）：没有 scrollback 可翻，退成上 / 下方向键。 */
    Keys,
}

/**
 * 终端的竖向滚动。手势给的是像素（[scrollBy]，正 = 手指往下、露出更早的内容），这里按前台程序的状态分三条路（[ScrollRoute]）：
 * 翻 scrollback 是逐像素的；另外两条攒够一行高（[cellHeight]）发一个滚轮事件 / 一个方向键，不足一行的留到下一次。
 *
 * 每次现判：程序进了备用屏、开了鼠标，下一段滚动就换路；scrollback 那条路只在正常屏上动。
 */
class TerminalScroller(
    private val controller: TerminalController,
    private val input: TerminalInput,
    private val state: TerminalViewState,
) {
    /** 一行的高度（像素），跟着字号变，由视图给。 */
    var cellHeight = 1f

    /** 滚轮事件上报的指针位置（从 0 起的格）：这次手势落指的地方。分了窗格的程序（herdr / tmux）按它决定滚哪一格。 */
    var anchorCol = 0
    var anchorRow = 0

    /** 攒着还没发出去的滚动量（发滚轮 / 方向键的那两条路）。 */
    private var pending = 0f

    /** 两指手势还没分出滚动 / 捏合的那一小段里，scrollback 已经滚出去的像素：判成捏合时退回去。 */
    private var undecided = 0f

    fun maxScrollPx(): Float = synchronized(controller.lock) { controller.emulator.screen.activeTranscriptRows * cellHeight }

    fun route(): ScrollRoute = synchronized(controller.lock) {
        when {
            MouseModes.of(controller.emulator).reporting -> ScrollRoute.Wheel
            controller.emulator.isAlternateBufferActive -> ScrollRoute.Keys
            else -> ScrollRoute.Scrollback
        }
    }

    /**
     * 滚 [delta] 像素，返回用掉了多少。[hold] = 两指手势还没分出滚动 / 捏合：滚轮 / 方向键发出去就收不回来，
     * 先攒着，判成滚动再发（[pinchDecided]），判成捏合就丢掉。
     */
    fun scrollBy(delta: Float, hold: Boolean): Float {
        val route = route()
        if (route == ScrollRoute.Scrollback) {
            pending = 0f
            val old = state.scrollPx
            val new = (old + delta).coerceIn(0f, maxScrollPx())
            state.scrollPx = new
            if (hold) undecided += new - old
            return new - old
        }
        pending += delta
        if (!hold) flush(route)
        return delta
    }

    /** 第二根手指落下了，开始判滚动 / 捏合。 */
    fun pinchBegan() {
        undecided = 0f
    }

    /** 两指手势分出结果了。捏合：判定前漏出去的那一点滚动退回去，攒着没发的丢掉；滚动：攒着的补发。 */
    fun pinchDecided(zoom: Boolean) {
        if (zoom) {
            state.scrollPx = (state.scrollPx - undecided).coerceIn(0f, maxScrollPx())
            pending = 0f
        } else {
            flush(route())
        }
    }

    /**
     * 屏幕内容变了：卷着的位置超出了现在能卷的范围（程序自己进了备用屏——那里没有 scrollback）就收回来，
     * 否则全屏程序会被画在偏下的地方、顶上空一截。
     */
    fun clamp() {
        if (state.scrollPx > 0f) state.scrollPx = state.scrollPx.coerceAtMost(maxScrollPx())
    }

    private fun flush(route: ScrollRoute) {
        if (route == ScrollRoute.Scrollback) return
        val h = cellHeight
        while (abs(pending) >= h) {
            val up = pending > 0
            pending += if (up) -h else h
            if (route == ScrollRoute.Wheel) {
                controller.mouse.wheel(up, anchorCol, anchorRow)
            } else {
                input.sendKey(if (up) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN)
            }
        }
    }
}
