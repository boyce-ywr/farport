package com.ywr.farport.feature.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Newline 状态机（README：自上而下五条）、前台识别、字节流里的键盘协议开关。 */
class NewlineTest {
    private val shell = Foreground(live = true)
    private val vim = Foreground(live = true, altScreen = true, title = "ywr@host: ~")
    private val claude = Foreground(live = true, altScreen = true, mouse = true, cursorHidden = true, title = "✳ Claude Code")
    private val codex = Foreground(live = true, altScreen = true, mouse = true, keyboardProtocol = true, title = "w", screen = { ">_ OpenAI Codex (v0.174.0)\n› Ask Codex to do anything" })

    // ── 五个状态 ──

    @Test fun `① 手动指定压过一切：AI CLI 发 ESC CR，Shell 发反斜杠 CR，Off 置灰`() {
        assertEquals(NewlineDecision(NewlineState.Manual, "\u001b\r"), Newline.decide(NewlineMode.AiCli, shell))
        assertEquals(NewlineDecision(NewlineState.Manual, "\\\r"), Newline.decide(NewlineMode.Shell, claude))
        assertEquals(NewlineDecision(NewlineState.Manual, null), Newline.decide(NewlineMode.Off, shell))
        // 认不出、没信息时手动指定照样生效（这正是它的用处）
        assertEquals("\u001b\r", Newline.decide(NewlineMode.AiCli, vim).bytes)
        assertEquals("\u001b\r", Newline.decide(NewlineMode.AiCli, Foreground(live = false)).bytes)
    }

    @Test fun `② 前台是白名单里的 AI CLI：发 1B 0D`() {
        val d = Newline.decide(NewlineMode.Auto, claude)
        assertEquals(NewlineState.AiCli, d.state)
        assertEquals(listOf(0x1b, 0x0d), d.bytes!!.map { it.code })
    }

    @Test fun `③ 行模式（没有任何全屏程序迹象）：发 5C 0D，续行`() {
        val d = Newline.decide(NewlineMode.Auto, shell)
        assertEquals(NewlineState.Line, d.state)
        assertEquals(listOf(0x5c, 0x0d), d.bytes!!.map { it.code })
        // 标题不算迹象：很多发行版的 bash 提示符自己就设标题
        assertEquals(NewlineState.Line, Newline.decide(NewlineMode.Auto, Foreground(live = true, title = "ywr@host: ~/dev")).state)
    }

    @Test fun `④ 有全屏程序迹象但认不出：置灰，不发任何字节`() {
        val d = Newline.decide(NewlineMode.Auto, vim)
        assertEquals(NewlineDecision(NewlineState.Unknown, null), d)
        assertFalse(d.enabled)
        for (fg in listOf(
            Foreground(live = true, mouse = true), Foreground(live = true, cursorHidden = true), Foreground(live = true, keyboardProtocol = true),
        )) assertEquals(NewlineState.Unknown, Newline.decide(NewlineMode.Auto, fg).state)
    }

    @Test fun `⑤ 没有信息（未连接、刚连上还没有输出）：置灰`() {
        assertEquals(NewlineDecision(NewlineState.NoInfo, null), Newline.decide(NewlineMode.Auto, Foreground(live = false)))
        // 没连上时就算残留着标题、备用屏也不猜
        assertEquals(NewlineState.NoInfo, Newline.decide(NewlineMode.Auto, Foreground(live = false, altScreen = true, title = "claude")).state)
    }

    @Test fun `Newline 任何状态都不发 0A，也不发单独的 0D`() {
        for (mode in NewlineMode.entries) for (fg in listOf(shell, vim, claude, codex, Foreground(live = false))) for (rec in listOf(false, true)) {
            val bytes = Newline.decide(mode, fg, rec).bytes ?: continue
            assertFalse("$mode", bytes.contains('\n'))
            assertTrue("$mode", bytes.length == 2 && bytes[1] == '\r')
        }
    }

    // ── 认前台 ──

    @Test fun `本地 shell 看前台进程名：claude codex 在白名单，别的全屏程序认不出，shell 自己是行模式`() {
        fun fg(vararg names: String, alt: Boolean = false) = Foreground(live = true, process = names.toList(), altScreen = alt)
        assertEquals(NewlineState.AiCli, Newline.decide(NewlineMode.Auto, fg("claude")).state)
        assertEquals(NewlineState.AiCli, Newline.decide(NewlineMode.Auto, fg("node", "codex", alt = true)).state)
        assertEquals(NewlineState.Line, Newline.decide(NewlineMode.Auto, fg("sh")).state)
        assertEquals(NewlineState.Unknown, Newline.decide(NewlineMode.Auto, fg("vi", alt = true)).state)
        // 进程名是准的：屏幕上、标题里有 claude 字样也不算
        assertEquals(NewlineState.Unknown, Newline.decide(NewlineMode.Auto, Foreground(live = true, process = listOf("less"), altScreen = true, title = "claude.md"), recognized = true).state)
    }

    @Test fun `白名单按文件名比，不分大小写，可带扩展名；相近的名字不算`() {
        for (ok in listOf("claude", "codex", "Claude", "codex.js", "claude.exe")) assertTrue(ok, Newline.isAiProgram(ok))
        for (no in listOf("claude-notes", "codex2", "xcodex", "node", "sh", "")) assertFalse(no, Newline.isAiProgram(no))
    }

    @Test fun `标题：单独成词的 claude codex 才算，路径里的不算`() {
        assertTrue(Newline.titleNames("✳ Claude Code"))
        assertTrue(Newline.titleNames("codex"))
        assertTrue(Newline.titleNames("ywr@host: claude"))
        assertFalse(Newline.titleNames("ywr@host: ~/dev/claude-notes"))
        assertFalse(Newline.titleNames("vim codex.md"))
        assertFalse(Newline.titleNames("w"))
        assertFalse(Newline.titleNames(null))
    }

    @Test fun `SSH：claude 靠标题认出来；开聊后标题换成话题也还认得，直到程序退出`() {
        val t = NewlineTracker()
        assertEquals(NewlineState.Line, t.observe(shell).state)
        assertEquals(NewlineState.AiCli, t.observe(claude).state)
        val chatting = Foreground(live = true, altScreen = true, mouse = true, cursorHidden = true, title = "⠂ Fix the login bug")
        assertEquals("\u001b\r", t.observe(chatting).bytes)
        // 退出：迹象全部消失，标题被清空 → 回到行模式；之后再进一个认不出的全屏程序不沿用之前的记忆
        assertEquals(NewlineState.Line, t.observe(Foreground(live = true, title = "")).state)
        assertEquals(NewlineState.Unknown, t.observe(vim).state)
    }

    @Test fun `SSH：codex 的标题里没有名字，靠启动横幅认；横幅滚走后还记得`() {
        val t = NewlineTracker()
        assertEquals(NewlineState.AiCli, t.observe(codex).state)
        val later = Foreground(live = true, altScreen = true, keyboardProtocol = true, title = "⠋ w", screen = { "› refactor the parser\n• Working (12s)" })
        assertEquals(NewlineState.AiCli, t.observe(later).state)
        // 没见过横幅的（接到一个已经在跑的会话上）认不出：置灰，等用户长按指定
        assertEquals(NewlineState.Unknown, NewlineTracker().observe(later).state)
    }

    @Test fun `行内渲染的 claude 只有光标隐藏这一条迹象，也认得出来`() {
        val inline = Foreground(live = true, cursorHidden = true, title = "✳ Claude Code")
        assertEquals(NewlineState.AiCli, NewlineTracker().observe(inline).state)
    }

    @Test fun `屏幕横幅只在有全屏迹象时才看：shell 里 cat 出一行 Claude Code 不会被当成 AI CLI`() {
        var read = 0
        val fg = Foreground(live = true, screen = { read++; "Claude Code v2.1.330" })
        assertEquals(NewlineState.Line, NewlineTracker().observe(fg).state)
        assertEquals(0, read)
    }

    // ── 长按指定 ──

    @Test fun `长按指定只对这次前台程序有效：程序退出（迹象全部消失）后回到 Auto`() {
        val t = NewlineTracker()
        t.observe(vim)
        assertEquals("\u001b\r", t.choose(NewlineMode.AiCli, vim).bytes)
        assertEquals(NewlineMode.AiCli, t.manual)
        assertEquals(NewlineState.Manual, t.observe(vim).state)
        // 退出到 shell
        assertEquals(NewlineState.Line, t.observe(shell).state)
        assertEquals(NewlineMode.Auto, t.manual)
    }

    @Test fun `在 shell 提示符下指定的（没见过全屏程序）一直保持，直到跑过一个全屏程序再退出`() {
        val t = NewlineTracker()
        t.choose(NewlineMode.Off, shell)
        assertNull(t.observe(shell).bytes)
        assertNull(t.observe(shell).bytes)
        assertEquals(NewlineMode.Off, t.manual)
        t.observe(vim)
        t.observe(shell)
        assertEquals(NewlineMode.Auto, t.manual)
    }

    @Test fun `选回 Auto 立刻按自动判定；decision 跟着每次 observe 更新`() {
        val t = NewlineTracker()
        t.choose(NewlineMode.Shell, claude)
        assertEquals("\\\r", t.decision.bytes)
        assertEquals(NewlineState.AiCli, t.choose(NewlineMode.Auto, claude).state)
        assertEquals("\u001b\r", t.decision.bytes)
    }

    @Test fun `菜单四项的顺序与键帽文字（纯英文）`() {
        assertEquals(listOf("Auto", "AI CLI", "Shell", "Off"), NewlineMode.entries.map { it.label })
    }

    // ── 进程名 ──

    @Test fun `cmdline 取进程名：直接执行、经解释器执行、登录 shell`() {
        assertEquals(listOf("claude"), ProcessNames.of("/usr/local/bin/claude\u0000--resume\u0000"))
        assertEquals(listOf("node", "codex"), ProcessNames.of("node\u0000/home/u/.local/bin/codex\u0000"))
        assertEquals(listOf("sh", "claude"), ProcessNames.of("sh\u0000-e\u0000./claude\u0000"))
        assertEquals(listOf("sh"), ProcessNames.of("-sh\u0000"))
        assertEquals(listOf("vi"), ProcessNames.of("vi\u0000notes.txt\u0000"))
        assertEquals(emptyList<String>(), ProcessNames.of(""))
    }

    @Test fun `stat 第 8 个字段是前台进程组；进程名里有空格和括号也数得对`() {
        assertEquals(4321, ProcessNames.foregroundGroup("1234 (sh) S 1000 1234 1234 34816 4321 4194304 0 0"))
        assertEquals(77, ProcessNames.foregroundGroup("9 (a) b (c)) R 1 9 9 34816 77 0"))
        assertNull(ProcessNames.foregroundGroup("9 (sh) S 1 9 9 0 -1 0"))
        assertNull(ProcessNames.foregroundGroup("garbage"))
    }

    // ── 键盘协议 ──

    private fun KeyboardProtocolSniffer.feed(s: String) = s.toByteArray().let { feed(it, it.size) }

    @Test fun `codex 的开关：CSI 大于号 7 u 压栈算打开，CSI 小于号 u 出栈算关闭`() {
        val k = KeyboardProtocolSniffer()
        k.feed("\u001b[?2004h\u001b[>4;0m\u001b[>7u\u001b[?1004h\u001b[?u")
        assertTrue(k.active)
        assertEquals(1, k.kittyDepth)
        k.feed("\u001b[<1u")
        assertFalse(k.active)
        k.feed("\u001b[<u")
        assertEquals("多出的出栈不会变成负数", 0, k.kittyDepth)
    }

    @Test fun `claude 只查询不打开（CSI 问号 u、CSI 大于号 4 m）：不算`() {
        val k = KeyboardProtocolSniffer()
        k.feed("\u001b[?25l\u001b[?2004h\u001b[?u\u001b[>4m\u001b[>0q\u001b[c")
        assertFalse(k.active)
    }

    @Test fun `modifyOtherKeys 打开算、关上不算；kitty 的 CSI 等号也认`() {
        val k = KeyboardProtocolSniffer()
        k.feed("\u001b[>4;2m")
        assertTrue(k.active)
        k.feed("\u001b[>4;0m")
        assertFalse(k.active)
        k.feed("\u001b[=5u")
        assertTrue(k.active)
        k.feed("\u001b[=0u")
        assertFalse(k.active)
    }

    @Test fun `序列被拆在两次读之间也认得；普通文字和别的 CSI 不误判`() {
        val k = KeyboardProtocolSniffer()
        k.feed("hello \u001b[31m>7u\u001b[0m \u001b[1;5u")
        assertFalse(k.active)
        k.feed("\u001b")
        k.feed("[>")
        k.feed("7")
        k.feed("u")
        assertTrue(k.active)
        k.reset()
        assertFalse(k.active)
    }
}
