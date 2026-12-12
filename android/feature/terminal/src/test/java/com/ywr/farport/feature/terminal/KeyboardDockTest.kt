package com.ywr.farport.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 键盘开着时面板与系统键盘互斥、切换（开关本身见 [KeyboardToggleTest]）。 */
class KeyboardDockTest {
    private val open = KeyboardPhase.Open

    @Test fun `内置键盘：底下是面板，终端不收系统输入法`() {
        assertEquals(Dock.Panel, KeyboardDock.dock(open, TerminalKeyboard.Panel, imeVisible = false))
        assertFalse(KeyboardDock.softKeyboard(open, TerminalKeyboard.Panel))
    }

    @Test fun `内置键盘开着，系统键盘弹出来了（别的输入框拿了焦点）：面板收起，不和它摞在一起`() {
        assertEquals(Dock.None, KeyboardDock.dock(open, TerminalKeyboard.Panel, imeVisible = true))
    }

    @Test fun `系统键盘：快捷键栏加系统键盘，键盘弹没弹都是快捷键栏`() {
        assertEquals(Dock.KeyBar, KeyboardDock.dock(open, TerminalKeyboard.System, imeVisible = false))
        assertEquals(Dock.KeyBar, KeyboardDock.dock(open, TerminalKeyboard.System, imeVisible = true))
        assertTrue(KeyboardDock.softKeyboard(open, TerminalKeyboard.System))
    }

    @Test fun `键盘关着 · 正在选：不管选的哪种、系统键盘在不在，底下都不放键盘，终端不收系统输入法`() {
        for (kind in TerminalKeyboard.entries) for (ime in listOf(false, true)) {
            assertEquals(Dock.None, KeyboardDock.dock(KeyboardPhase.Closed, kind, ime))
            assertEquals(Dock.Chooser, KeyboardDock.dock(KeyboardPhase.Choosing, kind, ime))
            assertFalse(KeyboardDock.softKeyboard(KeyboardPhase.Closed, kind))
            assertFalse(KeyboardDock.softKeyboard(KeyboardPhase.Choosing, kind))
        }
    }

    @Test fun `切换键点一次过去，再点一次回来`() {
        assertEquals(TerminalKeyboard.System, TerminalKeyboard.Panel.other)
        assertEquals(TerminalKeyboard.Panel, TerminalKeyboard.System.other)
    }

    @Test fun `系统键盘模式的快捷键栏一定有回面板的键：自定义键栏里没有就在最后一排补一个`() {
        val with = KeyBarPreset.DEFAULT.shownRows(800f)
        assertSame(with, KeyboardDock.withKeyboardKey(with))
        val without = listOf(listOf(BarKey(KeyAction.Esc)), listOf(BarKey(KeyAction.Up), BarKey(KeyAction.Down)))
        val fixed = KeyboardDock.withKeyboardKey(without)
        assertEquals(without[0], fixed[0])
        assertEquals(listOf(KeyAction.Up, KeyAction.Down, KeyAction.Keyboard), fixed[1].map { it.action })
        assertEquals(listOf(listOf(BarKey(KeyAction.Keyboard))), KeyboardDock.withKeyboardKey(emptyList()))
    }
}
