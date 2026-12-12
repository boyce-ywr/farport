package com.ywr.farport.feature.terminal

import android.os.SystemClock
import android.view.KeyEvent
import com.ywr.farport.core.keyboard.Chord
import com.ywr.farport.core.keyboard.Fn
import com.ywr.farport.core.keyboard.KeyboardState
import com.ywr.farport.core.keyboard.Mod
import com.ywr.farport.core.keyboard.Modifiers

/**
 * 输入路由：硬件键盘、IME、快捷条、终端键盘面板都汇到这里，统一叠加点亮 / 锁存的 Ctrl / Alt / Shift，
 * 然后交给 [TerminalController.sendInput]。
 *
 * @param clock 单调时钟（毫秒），判修饰键双击用；单测里换成假的。
 */
class TerminalInput(private val controller: TerminalController, private val clock: () -> Long = SystemClock::uptimeMillis) {

    /**
     * 修饰键：单击作用于下一个输入、然后自动松开；双击锁存。面板、快捷条、硬件键盘 / 输入法共用这一份，
     * 所以在面板上点亮 Ctrl 再从输入法打字母，出来的也是组合。
     */
    val mods = Modifiers()

    /** 终端键盘面板的状态（符号行第几页、Sym 层），跟着会话走。 */
    val keyboard = KeyboardState(mods)

    /** Newline 键的状态（手动指定的方式、认出的前台程序），只对这个会话生效。 */
    val newline = NewlineTracker()

    /** 每次用户输入后回调（渲染层用来滚回底部、清选区）。 */
    var onUserInput: (() -> Unit)? = null

    init {
        controller.onForegroundMayChange = { newline.observe(controller.foreground()) }
    }

    private fun consumeSticky(): Pair<Boolean, Boolean> = mods.consume(shift = false).let { it.ctrl to it.alt }

    private fun consumeShift(): Boolean = mods.consume(ctrlAlt = false).shift

    /** 粘滞键当前是否按下（快捷键盘画高亮、读屏报状态）。 */
    fun isOn(action: KeyAction): Boolean = when (action) {
        KeyAction.Ctrl -> mods.ctrl.on
        KeyAction.Alt -> mods.alt.on
        KeyAction.Shift -> mods.shift.on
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
            a == KeyAction.Ctrl -> mods.tap(Mod.Ctrl, clock())
            a == KeyAction.Alt -> mods.tap(Mod.Alt, clock())
            a == KeyAction.Shift -> mods.tap(Mod.Shift, clock())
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
        val (sCtrl, sAlt) = consumeSticky()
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
        val out = shiftEnter(code, ctrl, alt, shift) ?: KeyEncoder.encode(
            code, uc, ctrl, alt, shift, cursorApp, keypadApp, event.isNumLockOn,
        ) ?: return false
        controller.sendInput(out, event.eventTime)
        onUserInput?.invoke()
        return true
    }

    /**
     * Shift+Enter（硬件键盘、输入法、快捷条上点亮 Shift 再按 ⏎）。xterm 的老编码里它和 Enter 一样是 CR，
     * 在 AI CLI 里等于把写了一半的 prompt 提交出去。所以前台认出是 AI CLI（或用户手动指定了）时改发 ESC CR（换行不提交）；
     * 其它情况照旧是 CR——shell、vim 里 Shift+Enter 当 Enter 用是终端的惯例，不去动它。
     */
    private fun shiftEnter(keyCode: Int, ctrl: Boolean, alt: Boolean, shift: Boolean): String? {
        if (keyCode != KeyEvent.KEYCODE_ENTER || !shift || ctrl || alt) return null
        return newline.observe(controller.foreground()).bytes?.takeIf { it == Newline.AI_CLI }
    }

    /** 快捷条上的功能键（Esc、Tab、方向键等）。 */
    fun sendKey(keyCode: Int) {
        val (ctrl, alt) = consumeSticky()
        sendKey(keyCode, ctrl, alt, consumeShift())
    }

    private fun sendKey(keyCode: Int, ctrl: Boolean, alt: Boolean, shift: Boolean) {
        val cursorApp: Boolean
        val keypadApp: Boolean
        synchronized(controller.lock) {
            cursorApp = controller.emulator.isCursorKeysApplicationMode
            keypadApp = controller.emulator.isKeypadApplicationMode
        }
        (shiftEnter(keyCode, ctrl, alt, shift) ?: KeyEncoder.encode(keyCode, 0, ctrl, alt, shift, cursorApp, keypadApp))?.let {
            controller.sendInput(it)
            onUserInput?.invoke()
        }
    }

    // ── 终端键盘面板 ──（修饰键由面板自己消耗后随按键一起给过来）

    /** 面板上的可打印字：Ctrl 映射到控制字符，Alt 加 ESC 前缀；Shift 已经体现在大小写里。 */
    fun panelText(text: String, chord: Chord) {
        if (text.isEmpty()) return
        controller.sendInput(KeyEncoder.encodeText(text, chord.ctrl, chord.alt))
        onUserInput?.invoke()
    }

    /** 面板上的功能键。Enter 恒发 CR（提交 / 执行），不参与任何自适应，也不叠加修饰键。 */
    fun panelKey(fn: Fn, chord: Chord) {
        if (fn == Fn.Enter) return sendRaw("\r")
        sendKey(keyCodeOf(fn), chord.ctrl, chord.alt, chord.shift)
    }

    /**
     * 面板上的 Newline：按下这一刻当场判定（[Newline.decide]），发 ESC CR / 反斜杠 CR，或者什么都不发。
     * 返回判定结果：置灰时界面据此提示「长按可指定」。
     */
    fun pressNewline(): NewlineDecision {
        val d = newline.observe(controller.foreground())
        d.bytes?.let(::sendRaw)
        return d
    }

    /** Newline 长按菜单里选了一项。 */
    fun chooseNewline(mode: NewlineMode) {
        newline.choose(mode, controller.foreground())
    }

    /** IME 提交的文本或快捷条字符。 */
    fun commitText(text: CharSequence) {
        if (text.isEmpty()) return
        val (ctrl, alt) = consumeSticky()
        val shift = consumeShift()
        // 点亮 Shift 再从输入法按回车 = Shift+Enter（AI CLI 里换行不提交，见 shiftEnter）
        if (shift && (text.toString() == "\n" || text.toString() == "\r")) {
            shiftEnter(KeyEvent.KEYCODE_ENTER, ctrl, alt, true)?.let { return sendRaw(it) }
        }
        // 粘滞 Shift 作用于文字 = 大写
        val shifted = if (shift) text.toString().uppercase() else text.toString()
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

        fun keyCodeOf(fn: Fn): Int = when (fn) {
            Fn.Esc -> KeyEvent.KEYCODE_ESCAPE
            Fn.Tab -> KeyEvent.KEYCODE_TAB
            Fn.Left -> KeyEvent.KEYCODE_DPAD_LEFT
            Fn.Up -> KeyEvent.KEYCODE_DPAD_UP
            Fn.Down -> KeyEvent.KEYCODE_DPAD_DOWN
            Fn.Right -> KeyEvent.KEYCODE_DPAD_RIGHT
            Fn.Home -> KeyEvent.KEYCODE_MOVE_HOME
            Fn.End -> KeyEvent.KEYCODE_MOVE_END
            Fn.PgUp -> KeyEvent.KEYCODE_PAGE_UP
            Fn.PgDn -> KeyEvent.KEYCODE_PAGE_DOWN
            Fn.Ins -> KeyEvent.KEYCODE_INSERT
            Fn.Del -> KeyEvent.KEYCODE_FORWARD_DEL
            Fn.Backspace -> KeyEvent.KEYCODE_DEL
            Fn.Enter -> KeyEvent.KEYCODE_ENTER
        }
    }
}
