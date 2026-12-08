package com.ywr.waypoint.core.rdp

/**
 * 输入编码：把「X11 keysym + 按下/抬起」和「鼠标按钮掩码」翻成 RDP 的扫描码与指针标志。
 * 纯函数，便于单测；会话层（[RdpSession]）只负责把结果交给 native。
 */
object RdpInput {
    // MS-RDPBCGR 2.2.8.1.1.3.1.1.3 指针标志
    const val PTR_WHEEL_NEGATIVE = 0x0100
    const val PTR_WHEEL = 0x0200
    const val PTR_HWHEEL = 0x0400
    const val PTR_MOVE = 0x0800
    const val PTR_BUTTON1 = 0x1000 // 左
    const val PTR_BUTTON2 = 0x2000 // 右
    const val PTR_BUTTON3 = 0x4000 // 中
    const val PTR_DOWN = 0x8000

    /** 扩展键标志（与 FreeRDP 的 `RDP_SCANCODE_EXTENDED` 一致：0x100）。 */
    const val EXTENDED = 0x100

    /** 按钮掩码与 RFB 一致：bit0 左、bit1 中、bit2 右。 */
    const val BUTTON_LEFT = 1
    const val BUTTON_MIDDLE = 2
    const val BUTTON_RIGHT = 4

    /** 一个滚轮「格」= 120。 */
    const val WHEEL_DELTA = 120

    /**
     * 从旧按钮状态到新状态要发的指针事件（每个元素是 flags）。位置变了先发 MOVE，再按按钮逐个发按下/抬起。
     */
    fun pointerEvents(oldButtons: Int, newButtons: Int, moved: Boolean): List<Int> = buildList {
        if (moved || oldButtons == newButtons) add(PTR_MOVE)
        for ((mask, flag) in listOf(BUTTON_LEFT to PTR_BUTTON1, BUTTON_RIGHT to PTR_BUTTON2, BUTTON_MIDDLE to PTR_BUTTON3)) {
            val was = oldButtons and mask != 0
            val now = newButtons and mask != 0
            if (was != now) add(flag or if (now) PTR_DOWN else 0)
        }
    }

    /** 垂直滚轮：[notches] > 0 向上（远离用户）。一格一个事件。 */
    fun wheel(notches: Int, horizontal: Boolean = false): List<Int> {
        if (notches == 0) return emptyList()
        val base = if (horizontal) PTR_HWHEEL else PTR_WHEEL
        val one = if (notches > 0) base or WHEEL_DELTA else base or PTR_WHEEL_NEGATIVE or ((0x100 - WHEEL_DELTA) and 0xFF)
        return List(kotlin.math.abs(notches)) { one }
    }

    private val special: Map<Int, Int> = mapOf(
        0xFF08 to 0x0E, // BackSpace
        0xFF09 to 0x0F, // Tab
        0xFF0D to 0x1C, // Return
        0xFF8D to (0x1C or EXTENDED), // KP_Enter
        0xFF1B to 0x01, // Escape
        0xFF14 to 0x46, // Scroll_Lock
        0xFF61 to (0x37 or EXTENDED), // Print
        0xFF63 to (0x52 or EXTENDED), // Insert
        0xFFFF to (0x53 or EXTENDED), // Delete
        0xFF50 to (0x47 or EXTENDED), // Home
        0xFF57 to (0x4F or EXTENDED), // End
        0xFF55 to (0x49 or EXTENDED), // Prior
        0xFF56 to (0x51 or EXTENDED), // Next
        0xFF51 to (0x4B or EXTENDED), // Left
        0xFF52 to (0x48 or EXTENDED), // Up
        0xFF53 to (0x4D or EXTENDED), // Right
        0xFF54 to (0x50 or EXTENDED), // Down
        0xFFE1 to 0x2A, // Shift_L
        0xFFE2 to 0x36, // Shift_R
        0xFFE3 to 0x1D, // Control_L
        0xFFE4 to (0x1D or EXTENDED), // Control_R
        0xFFE9 to 0x38, // Alt_L
        0xFFEA to (0x38 or EXTENDED), // Alt_R
        0xFFE7 to (0x5B or EXTENDED), // Meta_L → 左 Win
        0xFFEB to (0x5B or EXTENDED), // Super_L
        0xFFEC to (0x5C or EXTENDED), // Super_R
        0xFF67 to (0x5D or EXTENDED), // Menu
        0xFFE5 to 0x3A, // Caps_Lock
        0xFF7F to 0x45, // Num_Lock
    ) + (1..10).associate { (0xFFBE + it - 1) to (0x3B + it - 1) } + mapOf(0xFFC8 to 0x57, 0xFFC9 to 0x58)

    /** US 布局下 ASCII 可打印字符的扫描码（带不带 Shift）。按着 Ctrl/Alt/Win 时用它们，否则快捷键在 Windows 上不生效。 */
    private val usLayout: Map<Char, Pair<Int, Boolean>> = buildMap {
        val rows = listOf(
            "1234567890-=" to 0x02,
            "qwertyuiop[]" to 0x10,
            "asdfghjkl;'" to 0x1E,
            "zxcvbnm,./" to 0x2C,
        )
        val shifted = mapOf(
            '1' to '!', '2' to '@', '3' to '#', '4' to '$', '5' to '%', '6' to '^', '7' to '&', '8' to '*',
            '9' to '(', '0' to ')', '-' to '_', '=' to '+', '[' to '{', ']' to '}', ';' to ':', '\'' to '"',
            ',' to '<', '.' to '>', '/' to '?',
        )
        for ((chars, start) in rows) {
            chars.forEachIndexed { i, c ->
                put(c, (start + i) to false)
                if (c.isLetter()) put(c.uppercaseChar(), (start + i) to true)
                shifted[c]?.let { put(it, (start + i) to true) }
            }
        }
        put('`', 0x29 to false); put('~', 0x29 to true)
        put('\\', 0x2B to false); put('|', 0x2B to true)
        put(' ', 0x39 to false)
    }

    sealed interface Key {
        data class Scancode(val code: Int, val needsShift: Boolean = false) : Key
        data class Unicode(val codepoint: Int) : Key
    }

    /**
     * keysym → 要发的键。[withShortcutModifier]：当前按着 Ctrl/Alt/Win（这时 ASCII 字符走扫描码，保证快捷键可用）。
     * 无法表示的返回 null。
     */
    fun key(keysym: Int, withShortcutModifier: Boolean): Key? {
        special[keysym]?.let { return Key.Scancode(it) }
        val cp = when {
            keysym in 0x20..0x7E || keysym in 0xA0..0xFF -> keysym
            keysym and 0xFF000000.toInt() == 0x01000000 -> keysym and 0x00FFFFFF
            else -> return null
        }
        if (cp == ' '.code) return Key.Scancode(0x39)
        if (withShortcutModifier && cp < 0x80) {
            usLayout[cp.toChar()]?.let { (code, shift) -> return Key.Scancode(code, shift) }
        }
        // RDP 的 Unicode 键盘事件只有 16 位：BMP 之外的字符拆成代理对由调用方各发一次
        return Key.Unicode(cp)
    }

    /** 码位 → UTF-16 代码单元（BMP 外拆成代理对）。 */
    fun utf16(cp: Int): IntArray = if (cp < 0x10000) intArrayOf(cp) else {
        val v = cp - 0x10000
        intArrayOf(0xD800 + (v ushr 10), 0xDC00 + (v and 0x3FF))
    }

    fun isShortcutModifier(keysym: Int): Boolean = keysym in setOf(0xFFE3, 0xFFE4, 0xFFE9, 0xFFEA, 0xFFE7, 0xFFEB, 0xFFEC)
}
