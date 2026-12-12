package com.ywr.farport.feature.terminal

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
    var shiftSticky by mutableStateOf(false)

    /** 每次用户输入后回调（渲染层用来滚回底部、清选区）。 */
    var onUserInput: (() -> Unit)? = null

    private fun consumeSticky(): Pair<Boolean, Boolean> {
        val r = ctrlSticky to altSticky
        if (ctrlSticky) ctrlSticky = false
        if (altSticky) altSticky = false
        return r
    }

    private fun consumeShift(): Boolean = shiftSticky.also { if (it) shiftSticky = false }

    /** 粘滞键当前是否按下（快捷键盘画高亮、读屏报状态）。 */
    fun isOn(action: KeyAction): Boolean = when (action) {
        KeyAction.Ctrl -> ctrlSticky
        KeyAction.Alt -> altSticky
        KeyAction.Shift -> shiftSticky
        else -> false
    }

    /**
     * 快捷键盘上的一个键（粘贴、显示键盘由界面自己处理）：
     * 功能键按 xterm 编码并叠加粘滞的 Ctrl / Alt / Shift；字符键与单个字符的自定义文本按输入文字处理（叠加 Ctrl / Alt）；
     * ^B / ^C 这类与多字符宏原样发出，不动粘滞键。
     */
    fun press(key: BarKey) {
        val a = key.action
        when {
            a == KeyAction.Ctrl -> ctrlSticky = !ctrlSticky
            a == KeyAction.Alt -> altSticky = !altSticky
            a == KeyAction.Shift -> shiftSticky = !shiftSticky
            a.keyCode != 0 -> sendKey(a.keyCode)
            a.char != null -> commitText(a.label)
            a.text != null -> sendRaw(a.text)
            a == KeyAction.Text -> {
                val text = runCatching { KeyText.decode(key.text.orEmpty()) }.getOrNull() ?: return
                if (text.codePointCount(0, text.length) == 1 && text[0] >= ' ') commitText(text) else sendRaw(text)
            }
        }
    }

    /** 原样发出（不叠加修饰键、不改换行）。 */
    fun sendRaw(text: String) {
        if (text.isEmpty()) return
        controller.sendInput(text)
        onUserInput?.invoke()
    }

    /** 硬件键盘 / IME 发来的 KeyEvent。返回 true 表示已处理。 */
    fun onKeyDown(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK || KeyEvent.isModifierKey(code) || isSystemKey(code)) return false
        val (sCtrl, sAlt) = if (ctrlSticky || altSticky) consumeSticky() else (false to false)
        val shift = event.isShiftPressed || consumeShift()
        val ctrl = event.isCtrlPressed || sCtrl
        // Alt 作为 Meta：左右 Alt 都发 ESC 前缀
        val alt = event.isAltPressed || sAlt
        val meta = event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK or KeyEvent.META_META_MASK).inv()
        val uc = event.getUnicodeChar(if (shift) meta or KeyEvent.META_SHIFT_ON else meta)
        if (uc and KeyCharacterMapCombining != 0) return true // 死键：忽略
        val cursorApp: Boolean
        val keypadApp: Boolean
        synchronized(controller.lock) {
            cursorApp = controller.emulator.isCursorKeysApplicationMode
            keypadApp = controller.emulator.isKeypadApplicationMode
        }
        val out = KeyEncoder.encode(
            code, uc, ctrl, alt, shift, cursorApp, keypadApp, event.isNumLockOn,
        ) ?: return false
        controller.sendInput(out, event.eventTime)
        onUserInput?.invoke()
        return true
    }

    /** 快捷条上的功能键（Esc、Tab、方向键等）。 */
    fun sendKey(keyCode: Int) {
        val (ctrl, alt) = consumeSticky()
        val shift = consumeShift()
        val cursorApp: Boolean
        val keypadApp: Boolean
        synchronized(controller.lock) {
            cursorApp = controller.emulator.isCursorKeysApplicationMode
            keypadApp = controller.emulator.isKeypadApplicationMode
        }
        KeyEncoder.encode(keyCode, 0, ctrl, alt, shift, cursorApp, keypadApp)?.let {
            controller.sendInput(it)
            onUserInput?.invoke()
        }
    }

    /** IME 提交的文本或快捷条字符。 */
    fun commitText(text: CharSequence) {
        if (text.isEmpty()) return
        val (ctrl, alt) = if (ctrlSticky || altSticky) consumeSticky() else (false to false)
        // 粘滞 Shift 作用于文字 = 大写
        val shifted = if (consumeShift()) text.toString().uppercase() else text.toString()
        // IME 的回车有的发 "\n"，终端要的是 CR
        val normalized = shifted.replace("\r\n", "\r").replace('\n', '\r')
        controller.sendInput(KeyEncoder.encodeText(normalized, ctrl, alt))
        onUserInput?.invoke()
    }

    /**
     * 粘贴。结尾的换行去掉：换行到了终端就是回车，剪贴板里的命令末尾常带一个，原样粘进去等于替用户按了回车。
     * 粘贴只把字放到光标处，执行不执行由用户自己按。中间的换行不动（多行内容本来就是多行）。
     */
    fun paste(text: String) {
        val body = text.trimEnd('\n', '\r')
        if (body.isEmpty()) return
        controller.paste(body)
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
