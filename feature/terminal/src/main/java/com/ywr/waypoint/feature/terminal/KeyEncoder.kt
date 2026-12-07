package com.ywr.waypoint.feature.terminal

import android.view.KeyEvent
import com.termux.terminal.KeyHandler

/**
 * 按键 → 发往终端的字节序列（纯函数，便于单测）。
 *
 * - 功能键（方向、F1-F12、Home/End、PgUp/PgDn、Tab、Enter、Backspace、Esc…）交给 Termux [KeyHandler]，
 *   它按 xterm 规则处理 Shift/Alt/Ctrl 修饰与 DECCKM/DECKPAM 应用模式；
 * - 可打印字符：Ctrl 映射到 C0 控制字符（Ctrl+A=0x01 …），Alt 作为 Meta 前缀 ESC。
 */
object KeyEncoder {

    fun encode(
        keyCode: Int,
        /** 去掉 Ctrl/Alt/Meta 后的 unicode 字符（保留 Shift/CapsLock），0 表示不是可打印键。 */
        unicodeChar: Int,
        ctrl: Boolean,
        alt: Boolean,
        shift: Boolean,
        cursorApp: Boolean = false,
        keypadApp: Boolean = false,
        numLock: Boolean = true,
    ): String? {
        if (keyCode == KeyEvent.KEYCODE_BACK) return null
        var mod = 0
        if (ctrl) mod = mod or KeyHandler.KEYMOD_CTRL
        if (alt) mod = mod or KeyHandler.KEYMOD_ALT
        if (shift) mod = mod or KeyHandler.KEYMOD_SHIFT
        if (numLock) mod = mod or KeyHandler.KEYMOD_NUM_LOCK
        KeyHandler.getCode(keyCode, mod, cursorApp, keypadApp)?.let { return it }

        if (unicodeChar <= 0) return null
        val cp = if (ctrl) ctrlCode(unicodeChar) ?: unicodeChar else unicodeChar
        val s = String(Character.toChars(cp))
        return if (alt) "\u001b$s" else s
    }

    /** 文本输入（IME 提交、快捷条字符）叠加粘滞修饰键。 */
    fun encodeText(text: String, ctrl: Boolean, alt: Boolean): String {
        if (!ctrl && !alt) return text
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (alt) sb.append('\u001b')
            sb.appendCodePoint(if (ctrl) ctrlCode(cp) ?: cp else cp)
        }
        return sb.toString()
    }

    /** xterm 的 Ctrl 映射；不可映射返回 null。 */
    fun ctrlCode(cp: Int): Int? = when (cp) {
        in 'a'.code..'z'.code -> cp - 'a'.code + 1
        in 'A'.code..'Z'.code -> cp - 'A'.code + 1
        ' '.code, '@'.code, '2'.code -> 0
        '['.code, '3'.code -> 27
        '\\'.code, '4'.code -> 28
        ']'.code, '5'.code -> 29
        '^'.code, '6'.code, '~'.code, '`'.code -> 30
        '_'.code, '7'.code, '/'.code, '-'.code -> 31
        '8'.code, '?'.code -> 127
        else -> null
    }
}
