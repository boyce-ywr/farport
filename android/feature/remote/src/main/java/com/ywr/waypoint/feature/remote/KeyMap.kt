package com.ywr.waypoint.feature.remote

import android.view.KeyEvent
import com.ywr.waypoint.core.vnc.Keysym

/**
 * Android 按键 → X11 keysym（VNC 直接用；RDP 侧再由 :core:rdp 翻成扫描码 / Unicode）。
 * 外接键盘的修饰键（Shift/Ctrl/Alt/Meta）作为独立按键转发，所以字符键只按「不带 Ctrl/Alt」的映射取字符。
 */
object KeyMap {
    private val special = mapOf(
        KeyEvent.KEYCODE_ENTER to Keysym.RETURN,
        KeyEvent.KEYCODE_NUMPAD_ENTER to Keysym.KP_ENTER,
        KeyEvent.KEYCODE_DEL to Keysym.BACKSPACE,
        KeyEvent.KEYCODE_FORWARD_DEL to Keysym.DELETE,
        KeyEvent.KEYCODE_TAB to Keysym.TAB,
        KeyEvent.KEYCODE_ESCAPE to Keysym.ESCAPE,
        KeyEvent.KEYCODE_DPAD_LEFT to Keysym.LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT to Keysym.RIGHT,
        KeyEvent.KEYCODE_DPAD_UP to Keysym.UP,
        KeyEvent.KEYCODE_DPAD_DOWN to Keysym.DOWN,
        KeyEvent.KEYCODE_MOVE_HOME to Keysym.HOME,
        KeyEvent.KEYCODE_MOVE_END to Keysym.END,
        KeyEvent.KEYCODE_PAGE_UP to Keysym.PAGE_UP,
        KeyEvent.KEYCODE_PAGE_DOWN to Keysym.PAGE_DOWN,
        KeyEvent.KEYCODE_INSERT to Keysym.INSERT,
        KeyEvent.KEYCODE_SHIFT_LEFT to Keysym.SHIFT_L,
        KeyEvent.KEYCODE_SHIFT_RIGHT to Keysym.SHIFT_R,
        KeyEvent.KEYCODE_CTRL_LEFT to Keysym.CONTROL_L,
        KeyEvent.KEYCODE_CTRL_RIGHT to Keysym.CONTROL_R,
        KeyEvent.KEYCODE_ALT_LEFT to Keysym.ALT_L,
        KeyEvent.KEYCODE_ALT_RIGHT to Keysym.ALT_R,
        KeyEvent.KEYCODE_META_LEFT to Keysym.SUPER_L,
        KeyEvent.KEYCODE_META_RIGHT to Keysym.SUPER_R,
        KeyEvent.KEYCODE_CAPS_LOCK to Keysym.CAPS_LOCK,
        KeyEvent.KEYCODE_NUM_LOCK to Keysym.NUM_LOCK,
        KeyEvent.KEYCODE_SCROLL_LOCK to Keysym.SCROLL_LOCK,
        KeyEvent.KEYCODE_SYSRQ to Keysym.PRINT,
        KeyEvent.KEYCODE_BREAK to Keysym.PAUSE,
        KeyEvent.KEYCODE_MENU to Keysym.MENU,
        KeyEvent.KEYCODE_SPACE to ' '.code,
    ) + (0 until 12).associate { (KeyEvent.KEYCODE_F1 + it) to Keysym.f(it + 1) }

    /**
     * [keyCode] + 该键在当前 Shift/CapsLock 状态下产生的字符 [unicodeChar]（`KeyEvent.getUnicodeChar(meta)`，0 = 无字符）。
     * 返回 null 表示不转发（音量键等）。
     */
    fun keysym(keyCode: Int, unicodeChar: Int): Int? {
        special[keyCode]?.let { return it }
        if (unicodeChar > 0 && unicodeChar and KeyCharacterMapCombining == 0) return Keysym.forChar(unicodeChar)
        return null
    }

    /** `KeyCharacterMap.COMBINING_ACCENT`：死键，不转发。 */
    private const val KeyCharacterMapCombining = 0x80000000.toInt()

    fun isModifierKey(keyCode: Int) = keyCode in setOf(
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT, KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT, KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
    )

    /** 系统自己要处理的键（返回、音量、电源等），画布不吞。 */
    fun isSystemKey(keyCode: Int) = keyCode in setOf(
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH,
    )
}

/**
 * 工具条上的粘滞修饰键：点一下 Ctrl，下一个按键（软键盘或工具条上的）按 Ctrl+键 发出，然后自动松开。
 * 纯逻辑，单测覆盖。
 */
class StickyModifiers {
    private val held = linkedSetOf<Int>()

    val active: Set<Int> get() = held

    fun toggle(keysym: Int) {
        if (!held.remove(keysym)) held += keysym
    }

    fun clear() = held.clear()

    /** 把一次「按下+抬起」包上当前的粘滞修饰键；修饰键用完即清空。 */
    fun wrap(keysym: Int): List<Pair<Int, Boolean>> {
        val mods = held.toList()
        held.clear()
        return mods.map { it to true } + listOf(keysym to true, keysym to false) + mods.reversed().map { it to false }
    }
}
