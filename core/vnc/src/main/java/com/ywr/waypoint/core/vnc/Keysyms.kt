package com.ywr.waypoint.core.vnc

/** X11 keysym（RFB 的 KeyEvent 用它）。只列会用到的。 */
object Keysym {
    const val BACKSPACE = 0xFF08
    const val TAB = 0xFF09
    const val RETURN = 0xFF0D
    const val ESCAPE = 0xFF1B
    const val INSERT = 0xFF63
    const val DELETE = 0xFFFF
    const val HOME = 0xFF50
    const val LEFT = 0xFF51
    const val UP = 0xFF52
    const val RIGHT = 0xFF53
    const val DOWN = 0xFF54
    const val PAGE_UP = 0xFF55
    const val PAGE_DOWN = 0xFF56
    const val END = 0xFF57
    const val PRINT = 0xFF61
    const val MENU = 0xFF67
    const val PAUSE = 0xFF13
    const val SCROLL_LOCK = 0xFF14
    const val CAPS_LOCK = 0xFFE5
    const val NUM_LOCK = 0xFF7F
    const val F1 = 0xFFBE // F1..F12 连续
    const val SHIFT_L = 0xFFE1
    const val SHIFT_R = 0xFFE2
    const val CONTROL_L = 0xFFE3
    const val CONTROL_R = 0xFFE4
    const val META_L = 0xFFE7
    const val META_R = 0xFFE8
    const val ALT_L = 0xFFE9
    const val ALT_R = 0xFFEA
    const val SUPER_L = 0xFFEB
    const val SUPER_R = 0xFFEC
    const val KP_ENTER = 0xFF8D

    fun f(n: Int): Int = F1 + (n - 1)

    /** 一个字符对应的 keysym：Latin-1 直接用码位，其余用 `0x01000000 + Unicode`（X11 约定）。换行当回车。 */
    fun forChar(c: Int): Int = when {
        c == '\n'.code || c == '\r'.code -> RETURN
        c == '\t'.code -> TAB
        c == 8 -> BACKSPACE
        c in 0x20..0x7E || c in 0xA0..0xFF -> c
        else -> 0x01000000 or c
    }

    /** keysym 是否是修饰键（Shift/Ctrl/Alt/Super/Meta）。 */
    fun isModifier(k: Int): Boolean = k in 0xFFE1..0xFFEE
}
