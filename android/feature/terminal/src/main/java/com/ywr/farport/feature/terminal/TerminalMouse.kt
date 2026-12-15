package com.ywr.farport.feature.terminal

import com.termux.terminal.TerminalEmulator

/**
 * 前台程序现在要什么样的鼠标事件（从仿真器的模式位读出来的一份快照）。
 *
 * [tracking] 是程序声明的上报范围，[protocol] 是事件的写法。两者是分开开的：
 * `CSI ? 1000 / 1002 / 1003 h` 选范围（三者互斥，后开的算数），`CSI ? 1006 h`（SGR）/ `CSI ? 1015 h`（urxvt）选写法，都没开就是最老的 X10 写法。
 */
class MouseModes(val tracking: Int, val protocol: Int) {
    /** 程序收不收鼠标事件：收就把点按 / 拖动 / 滚轮发给它，不收就一个字节都不发。 */
    val reporting: Boolean get() = tracking != OFF

    companion object {
        const val OFF = 0

        /** 1000：按下 / 抬起 / 滚轮。 */
        const val CLICK = 1

        /** 1002 / 1003：另外上报按住时的移动。 */
        const val DRAG = 2

        const val X10 = 0
        const val URXVT = 1
        const val SGR = 2

        /**
         * 从模式位判定。只要 1000 / 1002 / 1003 有一个开着就是有鼠标跟踪——**1003 单独出现也算**：Windows ConPTY 替控制台程序要鼠标时
         * 发的是 `CSI ? 1003 ; 1006 h`，没有 1000 / 1002。
         *
         * 备用屏里只看到 1006、没看到范围（中间那层只透传了一部分）：全屏程序特意选了 SGR 写法，当它要鼠标（按 1002 处理）。
         * 正常屏上只有 1006 不算：那里滚动手势翻的是我们自己的 scrollback，不能因为一个残留的写法开关就改成往 shell 里发滚轮。
         */
        fun of(click: Boolean, motion: Boolean, sgr: Boolean, urxvt: Boolean, altScreen: Boolean): MouseModes = MouseModes(
            tracking = when {
                motion -> DRAG
                click -> CLICK
                sgr && altScreen -> DRAG
                else -> OFF
            },
            protocol = if (sgr) SGR else if (urxvt) URXVT else X10,
        )

        /** 调用方持 [TerminalController.lock]。 */
        fun of(e: TerminalEmulator): MouseModes = of(
            click = e.isMouseTrackingActive, motion = e.isMouseMotionTracked,
            sgr = e.isMouseProtocolSgr, urxvt = e.isMouseProtocolUrxvt, altScreen = e.isAlternateBufferActive,
        )
    }
}

/**
 * 鼠标事件的字节。坐标是**字符格**（第几列、第几行，从 1 起），不是像素。
 *
 * | 写法 | 按下 | 按住移动 | 抬起 | 滚轮上 / 下 |
 * | --- | --- | --- | --- | --- |
 * | SGR（1006） | `ESC [ < 0 ; 列 ; 行 M` | `ESC [ < 32 ; 列 ; 行 M` | `ESC [ < 0 ; 列 ; 行 m` | `ESC [ < 64 / 65 ; 列 ; 行 M` |
 * | urxvt（1015） | `ESC [ 32 ; 列 ; 行 M` | `ESC [ 64 ; 列 ; 行 M` | `ESC [ 35 ; 列 ; 行 M` | `ESC [ 96 / 97 ; 列 ; 行 M` |
 * | X10 | `ESC [ M` + 三个字节（32 + 键、32 + 列、32 + 行） | 键 = 32 | 键 = 3 | 键 = 64 / 65 |
 *
 * X10 一个字节装不下 223 以上的行列号：钳到 223，不丢事件——丢了就可能只剩按下、没有抬起。
 */
object MouseEncoder {
    const val LEFT = 0
    const val MOTION = 32
    const val WHEEL_UP = 64
    const val WHEEL_DOWN = 65

    /** X10 / urxvt 写法里「抬起」不带是哪个键，统一是 3。 */
    private const val RELEASE = 3
    private const val X10_MAX = 255 - 32

    fun encode(protocol: Int, button: Int, col: Int, row: Int, pressed: Boolean): ByteArray {
        val c = col.coerceAtLeast(1)
        val r = row.coerceAtLeast(1)
        return when (protocol) {
            MouseModes.SGR -> "\u001b[<$button;$c;$r${if (pressed) 'M' else 'm'}".toByteArray(Charsets.US_ASCII)
            MouseModes.URXVT -> "\u001b[${32 + if (pressed) button else RELEASE};$c;${r}M".toByteArray(Charsets.US_ASCII)
            else -> byteArrayOf(
                0x1b, '['.code.toByte(), 'M'.code.toByte(), (32 + if (pressed) button else RELEASE).toByte(),
                (32 + c.coerceAtMost(X10_MAX)).toByte(), (32 + r.coerceAtMost(X10_MAX)).toByte(),
            )
        }
    }
}

/**
 * 把触摸手势变成发给前台程序的鼠标事件。每条终端会话一份（[TerminalController.mouse]），只在主线程上用。
 *
 * **按下必有抬起**：[press] 发出去之后，[release]、或者这次手势以任何方式结束时由调用方在 finally 里调的 [release]，一定补上抬起；
 * 重复调 [release] 只发一次。唯一不补的情况是程序中途把鼠标跟踪关了（退出了）——那时它不再读鼠标事件，补发的字节只会变成 shell 里的乱码。
 *
 * [modes] 每次现读：程序随时可能换写法、开关跟踪。[size] 是屏幕的（列数, 行数），事件钳在屏幕里。
 */
class MouseReporter(
    private val modes: () -> MouseModes,
    private val size: () -> Pair<Int, Int>,
    private val write: (ByteArray) -> Unit,
) {
    /** 左键现在是不是按着（按下发出去了、抬起还没发）。 */
    var pressed = false
        private set

    /** 上一个事件落在哪一格（从 1 起）。 */
    private var col = 1
    private var row = 1

    val reporting: Boolean get() = modes().reporting

    /** 收进屏幕里（[c] / [r] 从 0 起），记成从 1 起的行列号。返回这一格和上次是不是同一格。 */
    private fun moveTo(c: Int, r: Int): Boolean {
        val (cols, rows) = size()
        val nc = c.coerceIn(0, cols - 1) + 1
        val nr = r.coerceIn(0, rows - 1) + 1
        val same = nc == col && nr == row
        col = nc
        row = nr
        return same
    }

    private fun send(m: MouseModes, button: Int, down: Boolean) = write(MouseEncoder.encode(m.protocol, button, col, row, down))

    /** 左键按下（[c] / [r] 是从 0 起的格）。返回 false = 程序不收鼠标事件，什么都没发。上一次按下还没抬起的先补抬起。 */
    fun press(c: Int, r: Int): Boolean {
        release()
        val m = modes()
        if (!m.reporting) return false
        moveTo(c, r)
        send(m, MouseEncoder.LEFT, true)
        pressed = true
        return true
    }

    /** 按住移动到了这一格。同一格不重复发；程序只要了按下 / 抬起（1000）时不发，但位置记着，抬起落在这里。 */
    fun move(c: Int, r: Int) {
        if (!pressed) return
        val m = modes()
        if (!m.reporting) {
            pressed = false
            return
        }
        if (!moveTo(c, r) && m.tracking == MouseModes.DRAG) send(m, MouseEncoder.MOTION, true)
    }

    /** 左键抬起，落在上一个事件那一格。没按着就什么都不做。 */
    fun release() {
        if (!pressed) return
        pressed = false
        val m = modes()
        if (m.reporting) send(m, MouseEncoder.LEFT, false)
    }

    /** 点一下：按下 + 抬起，同一格。 */
    fun click(c: Int, r: Int) {
        if (press(c, r)) release()
    }

    /** 滚轮转一格，指针在 [c] / [r] 这一格上（程序据此决定滚哪个窗格）。返回 false = 程序不收鼠标事件。滚轮没有抬起。 */
    fun wheel(up: Boolean, c: Int, r: Int): Boolean {
        val m = modes()
        if (!m.reporting) return false
        val (cols, rows) = size()
        write(
            MouseEncoder.encode(
                m.protocol, if (up) MouseEncoder.WHEEL_UP else MouseEncoder.WHEEL_DOWN,
                c.coerceIn(0, cols - 1) + 1, r.coerceIn(0, rows - 1) + 1, true,
            ),
        )
        return true
    }
}
