package com.ywr.farport.feature.terminal

import com.ywr.farport.core.keyboard.Chord
import com.ywr.farport.core.keyboard.Fn
import com.ywr.farport.core.keyboard.KeySink
import com.ywr.farport.core.keyboard.ModState
import com.ywr.farport.core.keyboard.PanelKeys
import com.ywr.farport.core.keyboard.PanelOptions
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** 面板 → 终端：每个键最后写进会话的字节（Enter、Newline、Ctrl 组合、方向键、粘贴）。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PanelInputTest {
    private class Sink(var command: String? = null) : ShellSession {
        private val out = ByteArrayOutputStream()
        override val displayName = "t"
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        override fun foregroundCommand(): String? = command
        fun take(): String = out.toString(Charsets.UTF_8).also { out.reset() }
        fun hex(): String = take().toByteArray().joinToString(" ") { "%02X".format(it) }
    }

    private val session = Sink()
    private var now = 0L
    private val controller by lazy {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TerminalController(session)
    }
    private val input by lazy { TerminalInput(controller) { now } }

    /** 面板接到终端上的那一层（TerminalScreen 里是同样的几行）。 */
    private val sink = object : KeySink {
        override fun text(text: String, chord: Chord) = input.panelText(text, chord)
        override fun key(fn: Fn, chord: Chord) = input.panelKey(fn, chord)
        override fun newline() { input.pressNewline() }
        override fun newlineMode(index: Int) = input.chooseNewline(NewlineMode.entries[index])
        override fun paste() {}
        override fun ime() {}
        override fun hide() {}
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun tap(id: String) {
        val key = (0 until PanelKeys.PAGES).flatMap { PanelKeys.all(it, false) }.first { it.id == id }
        input.keyboard.fire(key, sink, PanelOptions(), now)
    }

    /** 模拟会话输出（远端 / 子进程打出来的字节）。 */
    private fun output(s: String) = controller.feedLocal(s)

    @Test fun `Enter 恒发 0D：shell、AI CLI、认不出的全屏程序、点着修饰键都一样`() {
        output("$ ")
        tap("enter"); assertEquals("0D", session.hex())
        output("\u001b]0;✳ Claude Code\u0007\u001b[?1049h\u001b[?25l")
        tap("enter"); assertEquals("0D", session.hex())
        tap("shift"); tap("enter"); assertEquals("0D", session.hex())
        tap("alt"); tap("ctrl"); tap("enter"); assertEquals("0D", session.hex())
    }

    @Test fun `Newline 在 shell 提示符下发 5C 0D（续行）`() {
        output("user@host:~$ ")
        tap("newline")
        assertEquals("5C 0D", session.hex())
        assertEquals(NewlineState.Line, input.newline.decision.state)
    }

    @Test fun `Newline 在 claude 里发 1B 0D（换行不提交）`() {
        output("\u001b[?25l\u001b[?2004h\u001b]0;✳ Claude Code\u0007\u001b[?1049h\u001b[?1000h\u001b[?1002h\u001b[?1003h\u001b[?1006h")
        tap("newline")
        assertEquals("1B 0D", session.hex())
    }

    @Test fun `Newline 在 codex 里发 1B 0D：标题里没有名字，靠屏幕上的启动横幅`() {
        output("\u001b[?2004h\u001b[>4;0m\u001b[>7u\u001b[?1049h\u001b[?1000h\u001b[2J\u001b[H>_ OpenAI Codex (v0.174.0)\r\n\r\n› Ask Codex to do anything")
        tap("newline")
        assertEquals("1B 0D", session.hex())
        // 横幅被刷掉之后还认得
        output("\u001b[2J\u001b[H› fix the test\r\n")
        tap("newline")
        assertEquals("1B 0D", session.hex())
    }

    @Test fun `Newline 在认不出的全屏程序里什么都不发；长按指定后按所选发`() {
        output("\u001b[?1049h\u001b[2J~\r\n~\r\n")
        tap("newline")
        assertEquals("", session.hex())
        assertFalse(input.newline.decision.enabled)
        sink.newlineMode(NewlineMode.AiCli.ordinal)
        assertTrue(input.newline.decision.enabled)
        tap("newline")
        assertEquals("1B 0D", session.hex())
        sink.newlineMode(NewlineMode.Shell.ordinal)
        tap("newline")
        assertEquals("5C 0D", session.hex())
        sink.newlineMode(NewlineMode.Off.ordinal)
        tap("newline")
        assertEquals("", session.hex())
        // 退出全屏程序：回到 Auto，行模式
        output("\u001b[?1049l$ ")
        tap("newline")
        assertEquals("5C 0D", session.hex())
        assertEquals(NewlineMode.Auto, input.newline.manual)
    }

    @Test fun `Newline 在还没有输出的会话里什么都不发`() {
        tap("newline")
        assertEquals("", session.hex())
        assertEquals(NewlineState.NoInfo, input.newline.decision.state)
    }

    @Test fun `本地 shell 按前台进程名判定，不看屏幕`() {
        session.command = "claude\u0000"
        output("$ ")
        tap("newline")
        assertEquals("1B 0D", session.hex())
        session.command = "-sh\u0000"
        tap("newline")
        assertEquals("5C 0D", session.hex())
        session.command = "top\u0000"
        output("\u001b[?1049h")
        tap("newline")
        assertEquals("", session.hex())
    }

    @Test fun `Ctrl 单击后 C 发 03、D 发 04；之后的字母不带 Ctrl`() {
        tap("ctrl"); tap("c"); assertEquals("03", session.hex())
        tap("ctrl"); tap("d"); assertEquals("04", session.hex())
        tap("c"); assertEquals("63", session.hex())
    }

    @Test fun `Ctrl 双击锁存：C D Z 连发 03 04 1A，再点一次 Ctrl 解除`() {
        tap("ctrl")
        now = 200
        tap("ctrl")
        assertEquals(ModState.Locked, input.mods.ctrl)
        tap("c"); tap("d"); tap("z")
        assertEquals("03 04 1A", session.hex())
        now = 5000
        tap("ctrl")
        tap("z"); assertEquals("7A", session.hex())
    }

    @Test fun `方向键、Tab、Esc、退格、第 3 页的键：xterm 编码，叠加修饰键`() {
        tap("left"); assertEquals("\u001b[D", session.take())
        tap("ctrl"); tap("right"); assertEquals("\u001b[1;5C", session.take())
        tap("shift"); tap("tab"); assertEquals("\u001b[Z", session.take())
        tap("esc"); assertEquals("\u001b", session.take())
        tap("backspace"); assertEquals("\u007f", session.take())
        tap("alt"); tap("x"); assertEquals("\u001bx", session.take())
        tap("home"); assertEquals("\u001b[H", session.take())
        tap("pgup"); assertEquals("\u001b[5~", session.take())
        tap("del"); assertEquals("\u001b[3~", session.take())
        tap("ins"); assertEquals("\u001b[2~", session.take())
        tap("ctrl_r"); assertEquals("\u0012", session.take())
    }

    @Test fun `方向键跟随应用光标键模式（DECCKM）`() {
        output("\u001b[?1h")
        tap("up")
        assertEquals("\u001bOA", session.take())
    }

    @Test fun `面板上点亮的修饰键对输入法、快捷键栏同样生效（同一份状态）`() {
        tap("ctrl")
        input.commitText("c")
        assertEquals("03", session.hex())
        input.press(BarKey(KeyAction.Alt))
        tap("b")
        assertEquals("1B 62", session.hex())
    }

    // ── 粘贴 ──

    @Test fun `粘贴：前台开了括号粘贴就包在 ESC 200 波浪号 和 ESC 201 波浪号 里，多行不会逐行提交`() {
        output("\u001b[?2004h")
        input.paste("line one\nline two\r\nline three\n")
        assertEquals("\u001b[200~line one\rline two\rline three\u001b[201~", session.take())
    }

    @Test fun `粘贴：前台没开括号粘贴时按原样发（换行成 CR），不加括号`() {
        input.paste("echo a\necho b")
        assertEquals("echo a\recho b", session.take())
        output("\u001b[?2004h\u001b[?2004l")
        input.paste("x\ny")
        assertEquals("x\ry", session.take())
    }

    @Test fun `粘贴：内容里伪造的结束括号被去掉，末尾的换行不替用户按回车`() {
        output("\u001b[?2004h")
        input.paste("safe\u001b[201~; rm -rf x\n")
        assertEquals("\u001b[200~safe[201~; rm -rf x\u001b[201~", session.take())
        input.paste("\n\n")
        assertEquals("空内容不发", "", session.take())
    }

    // ── 老路径上的 Shift+Enter ──

    @Test fun `Shift+Enter：AI CLI 里改发 1B 0D（不再误提交），shell 和别的全屏程序里照旧是 0D`() {
        output("$ ")
        input.press(BarKey(KeyAction.Shift)); input.press(BarKey(KeyAction.Enter))
        assertEquals("0D", session.hex())
        output("\u001b]0;✳ Claude Code\u0007\u001b[?25l")
        input.press(BarKey(KeyAction.Shift)); input.press(BarKey(KeyAction.Enter))
        assertEquals("1B 0D", session.hex())
        // 输入法的回车（提交的是换行符）也一样
        input.press(BarKey(KeyAction.Shift)); input.commitText("\n")
        assertEquals("1B 0D", session.hex())
        // 不带 Shift 的回车不受影响
        input.press(BarKey(KeyAction.Enter))
        assertEquals("0D", session.hex())
        // claude 退出（标题清空、光标回来），再进一个认不出的全屏程序
        output("\u001b]0;\u0007\u001b[?25h$ ")
        tap("newline"); assertEquals("5C 0D", session.hex())
        output("\u001b[?1049h")
        input.press(BarKey(KeyAction.Shift)); input.press(BarKey(KeyAction.Enter))
        assertEquals("0D", session.hex())
    }
}
