package com.ywr.farport.feature.terminal

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream

/**
 * 全屏程序开场时发给终端的模式序列——滚动 / 鼠标手势的测试拿它们当「前台程序」。
 * 靶机上的同一套在 `tools/terminal/faketui.py`（`--modes` 的取值与这里的名字一一对应），改一边要改另一边。
 *
 * 来源：[LINUX_HERDR] 是开发机上 herdr 0.9.5 的实测抓包（`docs/tui-scroll.md`）；[CONPTY] 是 Windows ConPTY 替控制台程序要鼠标时
 * 发的那一条（microsoft/terminal `src/host/inputBuffer.cpp` 的 `PassThroughWin32MouseRequest`），**没在真 Windows 机器上抓过**；
 * 其余几种是「中间那层只透传了一部分」的假设情形。
 */
object TuiFixtures {
    private const val E = "\u001b["
    private const val ALT = "${E}?1049h"

    /** 备用屏 + 完整的鼠标模式（Linux 上的 herdr：1000、1002、1003 依次开，写法 1015 再 1006）。 */
    const val LINUX_HERDR = "$ALT${E}?1000h${E}?1002h${E}?1003h${E}?1015h${E}?1006h"

    /** 备用屏 + ConPTY 的鼠标请求：只有 1003 和 1006，一条序列里两个参数。 */
    const val CONPTY = "$ALT${E}?1003;1006h"

    /** 备用屏 + 只透传了 1003（没有写法开关：X10）。 */
    const val ONLY_1003 = "$ALT${E}?1003h"

    /** 备用屏 + 只透传了 1006（范围开关被吞了）。 */
    const val ONLY_1006 = "$ALT${E}?1006h"

    /** 备用屏 + 只透传了 1000，后面的（1002 / 1003 / 1006…）被吞了：只收按下 / 抬起 / 滚轮，X10 写法。 */
    const val ONLY_1000 = "$ALT${E}?1000h"

    /** 备用屏 + 1000 配 urxvt 写法（老程序）。 */
    const val URXVT = "$ALT${E}?1000h${E}?1015h"

    /** 全屏但完全没有鼠标模式：vim / less / htop 的默认。vim 还会开应用光标键（方向键变成 `ESC O A`）。 */
    const val NO_MOUSE = ALT
    const val VIM = "$ALT${E}?1h"

    /** 正常屏上开了鼠标（不进备用屏的程序）。 */
    const val MAIN_SCREEN_MOUSE = "${E}?1002h${E}?1006h"

    /** 程序退出时的收尾：关鼠标、回正常屏。 */
    const val LEAVE = "${E}?1006l${E}?1015l${E}?1003l${E}?1002l${E}?1000l${E}?1049l"
    const val CONPTY_LEAVE = "${E}?1003;1006l${E}?1049l"

    /** 所有「程序要鼠标」的情形，连同各自的写法。 */
    val MOUSE = listOf(
        Triple("linux-herdr", LINUX_HERDR, MouseModes.SGR),
        Triple("conpty", CONPTY, MouseModes.SGR),
        Triple("only-1003", ONLY_1003, MouseModes.X10),
        Triple("only-1006", ONLY_1006, MouseModes.SGR),
        Triple("only-1000", ONLY_1000, MouseModes.X10),
        Triple("urxvt", URXVT, MouseModes.URXVT),
    )
}

/** 记下写进会话的全部字节的假会话。 */
class ByteSink : ShellSession {
    private val out = ByteArrayOutputStream()
    override val displayName = "t"
    override val state = MutableStateFlow<SessionState>(SessionState.Connected)
    override val latencyMs = MutableStateFlow<Int?>(null)
    override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
    override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
    override fun resize(columns: Int, rows: Int) {}
    override fun close() {}

    /** 取走到现在为止写进来的字节，一个字节一个字符（ESC 写成 `^[`，好比对）。 */
    fun take(): String = out.toByteArray().toString(Charsets.ISO_8859_1).replace("\u001b", "^[").also { out.reset() }
}
