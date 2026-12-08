package com.ywr.waypoint.feature.terminal

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyEncoderTest {
    private fun enc(code: Int, ch: Char = '\u0000', ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, app: Boolean = false) =
        KeyEncoder.encode(code, ch.code, ctrl, alt, shift, cursorApp = app)

    @Test fun printable() = assertEquals("a", enc(KeyEvent.KEYCODE_A, 'a'))
    @Test fun ctrlLetter() = assertEquals("\u0003", enc(KeyEvent.KEYCODE_C, 'c', ctrl = true))
    @Test fun ctrlUpperLetter() = assertEquals("\u0003", enc(KeyEvent.KEYCODE_C, 'C', ctrl = true, shift = true))
    @Test fun altIsMetaPrefix() = assertEquals("\u001bx", enc(KeyEvent.KEYCODE_X, 'x', alt = true))
    @Test fun ctrlAltCombination() = assertEquals("\u001b\u0001", enc(KeyEvent.KEYCODE_A, 'a', ctrl = true, alt = true))
    @Test fun ctrlBracketIsEsc() = assertEquals("\u001b", enc(KeyEvent.KEYCODE_LEFT_BRACKET, '[', ctrl = true))
    @Test fun ctrlSpaceIsNul() = assertEquals("\u0000", enc(KeyEvent.KEYCODE_SPACE, ' ', ctrl = true))
    @Test fun enter() = assertEquals("\r", enc(KeyEvent.KEYCODE_ENTER))
    @Test fun backspaceIsDel() = assertEquals("\u007f", enc(KeyEvent.KEYCODE_DEL))
    @Test fun escape() = assertEquals("\u001b", enc(KeyEvent.KEYCODE_ESCAPE))
    @Test fun tabAndBackTab() {
        assertEquals("\t", enc(KeyEvent.KEYCODE_TAB))
        assertEquals("\u001b[Z", enc(KeyEvent.KEYCODE_TAB, shift = true))
    }
    @Test fun arrowsNormalAndApplicationMode() {
        assertEquals("\u001b[A", enc(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("\u001bOA", enc(KeyEvent.KEYCODE_DPAD_UP, app = true))
        assertEquals("\u001b[1;5C", enc(KeyEvent.KEYCODE_DPAD_RIGHT, ctrl = true))
    }
    @Test fun functionKeysAndPaging() {
        assertEquals("\u001bOP", enc(KeyEvent.KEYCODE_F1))
        assertEquals("\u001b[5~", enc(KeyEvent.KEYCODE_PAGE_UP))
    }
    @Test fun backKeyIsNotConsumed() = assertNull(enc(KeyEvent.KEYCODE_BACK))
    @Test fun nonPrintableUnknown() = assertNull(enc(KeyEvent.KEYCODE_SHIFT_LEFT))

    @Test fun stickyModifiersOnText() {
        assertEquals("\u0003", KeyEncoder.encodeText("c", ctrl = true, alt = false))
        assertEquals("\u001bb", KeyEncoder.encodeText("b", ctrl = false, alt = true))
        assertEquals("ls", KeyEncoder.encodeText("ls", ctrl = false, alt = false))
    }
}
