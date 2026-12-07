package com.ywr.waypoint.feature.terminal

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 输入路由：硬件键盘、IME、快捷条都汇到这里，统一叠加粘滞的 Ctrl/Alt（快捷条上的开关），
 * 然后交给 [TerminalController.sendInput]。
 */
class TerminalInput(private val controller: TerminalController) {

    /** 快捷条上的粘滞修饰键：按一次作用于下一个输入，然后自动松开。 */
    var ctrlSticky by mutableStateOf(false)
    var altSticky by mutableStateOf(false)

    /** 每次用户输入后回调（渲染层用来滚回底部、清选区）。 */
    var onUserInput: (() -> Unit)? = null

    private fun consumeSticky(): Pair<Boolean, Boolean> {
        val r = ctrlSticky to altSticky
        if (ctrlSticky) ctrlSticky = false
        if (altSticky) altSticky = false
        return r
    }

    /** 硬件键盘 / IME 发来的 KeyEvent。返回 true 表示已处理。 */
    fun onKeyDown(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK || KeyEvent.isModifierKey(code) || isSystemKey(code)) return false
        val (sCtrl, sAlt) = if (ctrlSticky || altSticky) consumeSticky() else (false to false)
        val ctrl = event.isCtrlPressed || sCtrl
        // Alt 作为 Meta：左右 Alt 都发 ESC 前缀
        val alt = event.isAltPressed || sAlt
        val meta = event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK).inv()
        val uc = event.getUnicodeChar(meta)
        if (uc and KeyCharacterMapCombining != 0) return true // 死键：忽略
        val cursorApp: Boolean
        val keypadApp: Boolean
        synchronized(controller.lock) {
            cursorApp = controller.emulator.isCursorKeysApplicationMode
            keypadApp = controller.emulator.isKeypadApplicationMode
        }
        val out = KeyEncoder.encode(
            code, uc, ctrl, alt, event.isShiftPressed, cursorApp, keypadApp, event.isNumLockOn,
        ) ?: return false
        controller.sendInput(out, event.eventTime)
        onUserInput?.invoke()
        return true
    }

    /** 快捷条上的功能键（Esc、Tab、方向键等）。 */
    fun sendKey(keyCode: Int) {
        val (ctrl, alt) = consumeSticky()
        val cursorApp: Boolean
        val keypadApp: Boolean
        synchronized(controller.lock) {
            cursorApp = controller.emulator.isCursorKeysApplicationMode
            keypadApp = controller.emulator.isKeypadApplicationMode
        }
        KeyEncoder.encode(keyCode, 0, ctrl, alt, false, cursorApp, keypadApp)?.let {
            controller.sendInput(it)
            onUserInput?.invoke()
        }
    }

    /** IME 提交的文本或快捷条字符。 */
    fun commitText(text: CharSequence) {
        if (text.isEmpty()) return
        val (ctrl, alt) = if (ctrlSticky || altSticky) consumeSticky() else (false to false)
        // IME 的回车有的发 "\n"，终端要的是 CR
        val normalized = text.toString().replace("\r\n", "\r").replace('\n', '\r')
        controller.sendInput(KeyEncoder.encodeText(normalized, ctrl, alt))
        onUserInput?.invoke()
    }

    fun paste(text: String) {
        controller.paste(text)
        onUserInput?.invoke()
    }

    private fun isSystemKey(code: Int) = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_MENU,
        -> true
        else -> false
    }

    private companion object {
        const val KeyCharacterMapCombining = android.view.KeyCharacterMap.COMBINING_ACCENT
    }
}
