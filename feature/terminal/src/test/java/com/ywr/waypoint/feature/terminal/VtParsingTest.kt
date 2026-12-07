package com.ywr.waypoint.feature.terminal

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * VT 解析关键用例：CSI 光标/擦除、SGR（16/256/真色/属性）、备用屏、scrollback、宽字符、应答。
 * 这些是渲染层依赖的契约——fork 升级上游时这组测试必须保持通过。
 */
class VtParsingTest {

    private class Out : TerminalOutput() {
        val bytes = ByteArrayOutputStream()
        override fun write(data: ByteArray, offset: Int, count: Int) { bytes.write(data, offset, count) }
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
        fun text() = bytes.toString(Charsets.UTF_8)
    }

    private val out = Out()

    private fun emu(cols: Int = 20, rows: Int = 5, transcript: Int = 1000) =
        TerminalEmulator(out, cols, rows, 0, 0, transcript, null)

    private fun TerminalEmulator.feed(s: String): TerminalEmulator {
        val b = s.toByteArray(Charsets.UTF_8)
        append(b, b.size)
        return this
    }

    private fun TerminalEmulator.line(row: Int) = screen.getSelectedText(0, row, columns - 1, row).trimEnd()
    private fun TerminalEmulator.style(col: Int, row: Int) = screen.getStyleAt(row, col)

    // ── CSI ──

    @Test fun cursorPositionAndRelativeMoves() {
        val e = emu().feed("\u001b[3;7H")
        assertEquals(2, e.cursorRow); assertEquals(6, e.cursorCol)
        e.feed("\u001b[2A\u001b[3D")
        assertEquals(0, e.cursorRow); assertEquals(3, e.cursorCol)
        e.feed("\u001b[99;99H")
        assertEquals(4, e.cursorRow); assertEquals(19, e.cursorCol)
    }

    @Test fun eraseInLineAndDisplay() {
        val e = emu().feed("hello world\r\nsecond")
        e.feed("\u001b[1;6H\u001b[K")
        assertEquals("hello", e.line(0))
        assertEquals("second", e.line(1))
        e.feed("\u001b[2J")
        assertEquals("", e.line(0)); assertEquals("", e.line(1))
    }

    @Test fun insertAndDeleteCharacters() {
        val e = emu().feed("abcdef\u001b[1;3H\u001b[2P")
        assertEquals("abef", e.line(0))
        e.feed("\u001b[2@XY")
        assertEquals("abXYef", e.line(0))
    }

    @Test fun scrollRegion() {
        val e = emu(rows = 5).feed("1\r\n2\r\n3\r\n4\r\n5")
        e.feed("\u001b[2;4r\u001b[4;1H\n")
        assertEquals(listOf("1", "3", "4", "", "5"), (0..4).map { e.line(it) })
    }

    // ── SGR ──

    @Test fun sgrBasicColorsAndAttributes() {
        val e = emu().feed("\u001b[1;4;31;42mX\u001b[0mY")
        val s = e.style(0, 0)
        assertEquals(1, TextStyle.decodeForeColor(s))
        assertEquals(2, TextStyle.decodeBackColor(s))
        val fx = TextStyle.decodeEffect(s)
        assertTrue(fx and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0)
        assertTrue(fx and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE != 0)
        val y = e.style(1, 0)
        assertEquals(TextStyle.COLOR_INDEX_FOREGROUND, TextStyle.decodeForeColor(y))
        assertEquals(TextStyle.COLOR_INDEX_BACKGROUND, TextStyle.decodeBackColor(y))
        assertEquals(0, TextStyle.decodeEffect(y))
    }

    @Test fun sgrBrightAnd256Colors() {
        val e = emu().feed("\u001b[91mA\u001b[38;5;196;48;5;21mB")
        assertEquals(9, TextStyle.decodeForeColor(e.style(0, 0)))
        assertEquals(196, TextStyle.decodeForeColor(e.style(1, 0)))
        assertEquals(21, TextStyle.decodeBackColor(e.style(1, 0)))
    }

    @Test fun sgrTrueColor() {
        val e = emu().feed("\u001b[38;2;10;20;30;48;2;200;100;50mT")
        assertEquals(0xff0a141e.toInt(), TextStyle.decodeForeColor(e.style(0, 0)))
        assertEquals(0xffc86432.toInt(), TextStyle.decodeBackColor(e.style(0, 0)))
    }

    @Test fun sgrInverseItalicStrikeAndDefaultReset() {
        val e = emu().feed("\u001b[7;3;9mI\u001b[27;23;29;39;49mJ")
        val fx = TextStyle.decodeEffect(e.style(0, 0))
        assertTrue(fx and TextStyle.CHARACTER_ATTRIBUTE_INVERSE != 0)
        assertTrue(fx and TextStyle.CHARACTER_ATTRIBUTE_ITALIC != 0)
        assertTrue(fx and TextStyle.CHARACTER_ATTRIBUTE_STRIKETHROUGH != 0)
        assertEquals(0, TextStyle.decodeEffect(e.style(1, 0)))
    }

    // ── 备用屏 ──

    @Test fun alternateScreen1049SavesAndRestoresMainScreen() {
        val e = emu().feed("main text\r\nprompt$ ")
        val (row, col) = e.cursorRow to e.cursorCol
        e.feed("\u001b[?1049h")
        assertTrue(e.isAlternateBufferActive)
        assertEquals("", e.line(0))
        e.feed("\u001b[Halt screen")
        assertEquals("alt screen", e.line(0))
        e.feed("\u001b[?1049l")
        assertFalse(e.isAlternateBufferActive)
        assertEquals("main text", e.line(0))
        assertEquals(row, e.cursorRow); assertEquals(col, e.cursorCol)
    }

    @Test fun alternateScreenHasNoScrollback() {
        val e = emu(rows = 3).feed("\u001b[?1049h")
        repeat(10) { e.feed("line$it\r\n") }
        assertEquals(0, e.screen.activeTranscriptRows)
        e.feed("\u001b[?1049l")
        assertEquals(0, e.screen.activeTranscriptRows)
    }

    // ── scrollback ──

    @Test fun scrollbackKeepsOldLines() {
        val e = emu(rows = 5, transcript = 100)
        repeat(30) { e.feed("L$it\r\n") }
        assertEquals(26, e.screen.activeTranscriptRows)
        assertEquals("L0", e.line(-26))
        assertEquals("L29", e.line(3))
    }

    @Test fun scrollbackIsBoundedByConfiguredSize() {
        val e = emu(rows = 5, transcript = 100)
        repeat(500) { e.feed("L$it\r\n") }
        assertEquals(95, e.screen.activeTranscriptRows)
    }

    @Test fun largeScrollbackUpTo200kAndColumnResize() {
        val e = emu(cols = 80, rows = 40, transcript = TerminalController.MAX_SCROLLBACK)
        val chunk = StringBuilder()
        for (i in 0 until 100_000) chunk.append("line ").append(i).append("\r\n")
        e.feed(chunk.toString())
        assertEquals(100_000 - 40 + 1, e.screen.activeTranscriptRows)
        assertEquals("line 0", e.line(-e.screen.activeTranscriptRows))
        // 旋转屏幕：列数变化走 fork 后的按需分配路径，不应 OOM，内容保持
        e.resize(60, 30, 0, 0)
        assertEquals("line 99999", e.line(e.cursorRow - 1))
        assertEquals("line 0", e.line(-e.screen.activeTranscriptRows))
    }

    // ── 宽字符 / 应答 / 粘贴 ──

    @Test fun wideCharactersTakeTwoColumns() {
        val e = emu().feed("中文ab")
        assertEquals(6, e.cursorCol)
        assertEquals("中文ab", e.line(0))
    }

    @Test fun deviceAttributesAreAnswered() {
        emu().feed("\u001b[c")
        assertTrue(out.text().startsWith("\u001b[?"))
    }

    @Test fun cursorPositionReport() {
        emu().feed("\u001b[2;5H\u001b[6n")
        assertEquals("\u001b[2;5R", out.text())
    }

    @Test fun bracketedPaste() {
        val e = emu().feed("\u001b[?2004h")
        e.paste("a\nb")
        assertEquals("\u001b[200~a\rb\u001b[201~", out.text())
    }

    @Test fun applicationCursorKeysMode() {
        val e = emu().feed("\u001b[?1h")
        assertTrue(e.isCursorKeysApplicationMode)
        e.feed("\u001b[?1l")
        assertFalse(e.isCursorKeysApplicationMode)
    }
}
