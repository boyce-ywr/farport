package com.ywr.farport.core.mux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Windows 主机（PowerShell）的探测：命令生成、结果解析、找可执行文件的顺序、失败分类、方言的试错与记忆，
 * 以及 POSIX 主机那条路一个字节都没变。
 *
 * 带「真机」字样的样本是 2026-12-16 在 Windows OpenSSH 9.5 + PowerShell 5.1（中文系统，代码页 936）上抓的原始返回。
 */
class MuxWindowsTest {
    @get:Rule val tmp = TemporaryFolder()

    // ---------- 真机样本 ----------

    /** v1.6.1 把 tmux 的 POSIX 探测发给 PowerShell：退出码 1，stderr 是 GBK（按 UTF-8 读成 U+FFFD）。 */
    private val psRejectsTmuxProbe = MuxResult(
        1, "",
        "\uFFFD\u05B7\uFFFD\uFFFD\uFFFD\u022B\uFFFD\uFFFD\uFFFD\uFFFD\u05B9\uFFFD\uFFFD: '\uFFFD\uFFFD\r\n" +
            "    + CategoryInfo          : ParserError: (:) [], ParentContainsErrorRecordException\r\n" +
            "    + FullyQualifiedErrorId : TerminatorExpectedAtEndOfString\r\n \r\n",
    )

    /** 同上，herdr 那条：报错文案里的 `(checked PATH, …)` 被当成子表达式执行。 */
    private val psRejectsHerdrProbe = MuxResult(
        1, "",
        "checked : \uFFFD\u07B7\uFFFD\uFFFD\uFFFD\uFFFDchecked\uFFFD\uFFFD\uFFFD\uFFFD\u02B6\uFFFD\uFFFD\u03AA cmdlet\r\n" +
            "\uFFFD\uFFFD\uFFFD\uFFFD\u03BB\uFFFD\uFFFD \uFFFD\uFFFD:5 \uFFFD\u05B7\uFFFD: 55\r\n" +
            "+     printf '\\''%s\\n'\\'' '\\''Farport: herdr not found (checked PATH, H ...\r\n" +
            "+                                                       ~~~~~~~\r\n" +
            "    + CategoryInfo          : ObjectNotFound: (checked:String) [], CommandNotFoundException\r\n" +
            "    + FullyQualifiedErrorId : CommandNotFoundException\r\n \r\n",
    )

    /** PowerShell 探测 herdr 的真机输出（Administrator 账号：只有一个没在跑的 default）。 */
    private val winHerdrListed = MuxResult(
        0,
        "herdr 0.9.5\n${MuxScripts.LIST_MARK}\n" +
            """{"sessions":[{"default":true,"name":"default","running":false,"session_dir":"C:\\Users\\administrator\\AppData\\Roaming\\herdr","socket_path":"C:\\Users\\administrator\\AppData\\Roaming\\herdr\\herdr.sock"}]}""" +
            "\n${MuxScripts.RC_MARK} 0\n\n${MuxWinScripts.EXIT_MARK} 0\n",
        "",
    )

    /** PowerShell 探测 tmux 的真机输出：脚本里 `exit 127`，经 sshd 那层 PowerShell 之后退出码只剩 1。 */
    private val winTmuxMissing = MuxResult(
        1, "\n${MuxWinScripts.EXIT_MARK} 127\n",
        "Farport: tmux not found (checked PATH, the usual install folders and running processes)\r\n",
    )

    /** 把 PowerShell 写法发给 POSIX 主机（WSL 当默认 shell、主机重装成了 Linux）。 */
    private val shRejectsPowerShell = MuxResult(127, "", "bash: line 1: powershell: command not found\n")

    private fun decoded(command: String): String = MuxWinScripts.decode(command) ?: throw AssertionError("不是 PowerShell 命令：$command")

    // ---------- 命令生成 ----------

    @Test
    fun powerShellProbeIsOneAsciiLineThatFitsCmd() {
        for (kind in MuxKind.entries) {
            val cmd = MuxWinScripts.probe(kind)
            assertTrue(cmd.startsWith("powershell -NoLogo -NoProfile -NonInteractive -EncodedCommand "))
            // 整行只有字母数字和 base64 符号：sshd 交给 PowerShell 还是 cmd.exe 都不用转义，也没有一个引号
            assertTrue("$kind: $cmd", Regex("[A-Za-z0-9+/= -]+").matches(cmd))
            assertTrue("$kind 的探测命令 ${cmd.length} 个字符，cmd.exe 一行最多 8191", cmd.length < MuxWinScripts.MAX_COMMAND)
        }
        // 最长的会话名 + 接管 + 独立 socket 也要放得下
        val longest = MuxWinScripts.attach(MuxKind.Tmux, "n".repeat(MuxKind.MAX_NAME), detachOthers = true, socket = "s".repeat(32))
        assertTrue("${longest.length}", longest.length < MuxWinScripts.MAX_COMMAND)
    }

    @Test
    fun powerShellProbeScript() {
        val herdr = decoded(MuxWinScripts.probe(MuxKind.Herdr))
        assertTrue(herdr, herdr.contains("\$v=(& \$e '--version') -join \"`n\""))
        assertTrue(herdr, herdr.contains("\$l=(& \$e 'session' 'list' '--json') -join \"`n\""))
        assertTrue(herdr, herdr.contains("[Console]::Out.Write(\$v+\"`n__FARPORT_MUX_LIST__`n\")"))
        assertTrue(herdr, herdr.contains("[Console]::Out.Write(\$l+\"`n__FARPORT_MUX_RC__ \$r`n\")"))
        assertTrue(herdr, herdr.trimEnd().endsWith("Q 0"))
        // 结束标记带着真实退出码；找不到以 127 结束，stderr 一行 Farport: … not found
        assertTrue(herdr, herdr.contains("function Q(\$c){[Console]::Out.Write(\"`n__FARPORT_MUX_EXIT__ \$c`n\");exit \$c}"))
        assertTrue(herdr, herdr.contains("if(-not \$e){[Console]::Error.WriteLine('Farport: herdr not found"))
        assertTrue(herdr, herdr.contains("Q 127}"))
        // 输出切到无 BOM 的 UTF-8，进度关掉
        assertTrue(herdr, herdr.contains("[Console]::OutputEncoding=New-Object Text.UTF8Encoding \$false"))
        assertTrue(herdr, herdr.startsWith("\$ProgressPreference='SilentlyContinue'"))

        val tmux = decoded(MuxWinScripts.probe(MuxKind.Tmux, socket = "it's"))
        assertTrue(tmux, tmux.contains("\$v=(& \$e '-V') -join"))
        assertTrue(tmux, tmux.contains("& \$e '-u' '-L' 'it''s' 'list-sessions' '-F' '${MuxParsing.TMUX_FORMAT}'"))
        // 模块加载要几百毫秒：脚本里不许出现这些 cmdlet
        for (script in listOf(herdr, tmux)) {
            for (slow in listOf("Get-Command", "Get-ChildItem", "Get-Process", "Sort-Object", "Test-Path", "Select-Object", "Where-Object")) {
                assertFalse("$slow 会触发模块加载", script.contains(slow))
            }
        }
    }

    @Test
    fun powerShellQuoting() {
        assertEquals("'plain'", MuxWinScripts.quote("plain"))
        assertEquals("'it''s'", MuxWinScripts.quote("it's"))
        // PowerShell 把弯引号也当单引号的定界符
        assertEquals("'a\u2018\u2018b\u2019\u2019c'", MuxWinScripts.quote("a\u2018b\u2019c"))
        // 这些在单引号里都是字面量，不用动
        assertEquals("'\$(calc) `n \"x\" ; | & #{y}'", MuxWinScripts.quote("\$(calc) `n \"x\" ; | & #{y}"))
        assertEquals("& \$e 'session' 'stop' 'a b' '--json'\nQ \$LASTEXITCODE", MuxWinScripts.op(listOf("session", "stop", "a b", "--json")))
    }

    @Test
    fun encodeRoundTripsNonAscii() {
        val script = "[Console]::Out.Write('会话「work」已不存在。')"
        assertEquals(script, MuxWinScripts.decode(MuxWinScripts.encode(script)))
        assertNull(MuxWinScripts.decode(MuxScripts.probe(MuxKind.Tmux)))
    }

    // ---------- 找可执行文件的顺序 ----------

    @Test
    fun herdrLookupOrderOnWindows() {
        assertEquals(
            listOf(WinLookup.Path, WinLookup.HerdrCurrent, WinLookup.HerdrReleases, WinLookup.CargoBin, WinLookup.LocalBin, WinLookup.RunningProcess),
            MuxWinScripts.lookups(MuxKind.Herdr),
        )
        val script = MuxWinScripts.script(MuxKind.Herdr, "Q 0")
        val marks = listOf(
            "\"\$env:PATH\".Split(';')",
            "T \"\$HOME\\.herdr\\packages\\standalone\\current\\herdr.exe\"",
            "[IO.Directory]::GetDirectories(\"\$HOME\\.herdr\\packages\\standalone\\releases\")",
            "T \"\$HOME\\.cargo\\bin\\herdr.exe\"",
            "T \"\$HOME\\.local\\bin\\herdr.exe\"",
            "[Diagnostics.Process]::GetProcessesByName('herdr')",
            "if(-not \$e){[Console]::Error.WriteLine(",
        )
        val at = marks.map { script.indexOf(it) }
        assertTrue("每一步都在脚本里：$at\n$script", at.all { it >= 0 })
        assertEquals("脚本里的先后就是查找顺序", at.sorted(), at)
        // 先找到的算数：T 只在还没找到时才记
        assertTrue(script.contains("function T(\$p){if(-not \$script:e -and \$p){try{if([IO.File]::Exists(\$p)){\$script:e=\$p}}catch{}}}"))
        // PATH 里依次试 .exe / .cmd / .bat，PATH 项两头的引号去掉
        assertTrue(script.contains("\$d=\$d.Trim().Trim('\"');if(\$d){foreach(\$x in '.exe','.cmd','.bat'){T \"\$d\\herdr\$x\"}}"))
        // releases 下多个版本：按改动时间从新到旧
        assertTrue(script.contains("[Array]::Sort(\$k,\$ds);[Array]::Reverse(\$ds);\$ds|%{T \"\$_\\herdr.exe\"}"))
    }

    @Test
    fun tmuxLookupOrderOnWindows() {
        assertEquals(listOf(WinLookup.Path, WinLookup.ScoopShims, WinLookup.Msys2, WinLookup.RunningProcess), MuxWinScripts.lookups(MuxKind.Tmux))
        val script = MuxWinScripts.script(MuxKind.Tmux, "Q 0")
        val at = listOf(
            "\"\$env:PATH\".Split(';')", "T \"\$HOME\\scoop\\shims\\tmux.exe\"", "T \"\$env:SystemDrive\\msys64\\usr\\bin\\tmux.exe\"",
            "GetProcessesByName('tmux')",
        ).map { script.indexOf(it) }
        assertTrue("$at", at.all { it >= 0 })
        assertEquals(at.sorted(), at)
        assertFalse("tmux 不去 herdr 的安装目录里找", script.contains(".herdr"))
    }

    // ---------- 结果解析 ----------

    @Test
    fun unwrapTakesExitCodeFromTheMarker() {
        val ok = MuxWinScripts.unwrap(winHerdrListed)!!
        assertEquals(0, ok.exitCode)
        assertFalse(ok.stdout.contains(MuxWinScripts.EXIT_MARK))
        assertTrue(ok.stdout.endsWith("${MuxScripts.RC_MARK} 0\n"))

        // 外层退出码是 1，真实的 127 在标记里
        val missing = MuxWinScripts.unwrap(winTmuxMissing)!!
        assertEquals(127, missing.exitCode)

        // CRLF、BOM、stderr 里的 CLIXML 进度块
        val noisy = MuxWinScripts.unwrap(
            MuxResult(
                0, "\uFEFFherdr 0.9.5\r\n${MuxScripts.LIST_MARK}\r\n{\"sessions\":[]}\r\n${MuxScripts.RC_MARK} 0\r\n\r\n${MuxWinScripts.EXIT_MARK} 0\r\n",
                "#< CLIXML\r\n<Objs Version=\"1.1.0.1\" xmlns=\"http://schemas.microsoft.com/powershell/2004/04\"><Obj S=\"progress\" RefId=\"0\"></Obj></Objs>",
            ),
        )!!
        assertTrue(noisy.stdout.startsWith("herdr 0.9.5\n"))
        assertEquals("", noisy.stderr.trim())

        // 没有标记 = 没被 PowerShell 跑起来
        assertNull(MuxWinScripts.unwrap(shRejectsPowerShell))
        assertNull(MuxWinScripts.unwrap(psRejectsTmuxProbe))
        // 标记后面没有数字（工具没起来，$LASTEXITCODE 是空的）：退出码未知，不当成功
        assertNull(MuxWinScripts.unwrap(MuxResult(1, "\n${MuxWinScripts.EXIT_MARK} \n", ""))!!.exitCode)
    }

    @Test
    fun parsesWindowsHerdrProbe() {
        val r = MuxWinScripts.unwrap(winHerdrListed)!!
        val p = MuxProbes.parse(MuxKind.Herdr, r.exitCode, r.stdout, r.stderr, MuxShell.PowerShell)
        assertEquals(MuxAvailability.Available("herdr 0.9.5"), p.availability)
        assertEquals(MuxShell.PowerShell, p.shell)
        val s = p.listing!!.sessions.single()
        assertEquals("default", s.name)
        assertFalse(s.running)
        assertNull(s.problem)
        assertEquals("C:\\Users\\administrator\\AppData\\Roaming\\herdr", s.directory)
        assertFalse("default 会话的数据就在 herdr 根目录，不能改名", s.renamable)
    }

    @Test
    fun windowsSessionPathsAndUnreachableServer() {
        // 真机：服务端是别的账号起的，herdr 报 running:false + connection_error
        val json = """{"sessions":[
            {"connection_error":"For an elevated server, use an administrator terminal. 拒绝访问。 (os error 5)","default":true,"name":"default","running":false,"session_dir":"C:\\Users\\ywr\\AppData\\Roaming\\herdr"},
            {"default":false,"name":"agents","running":false,"session_dir":"C:\\Users\\ywr\\AppData\\Roaming\\herdr\\sessions\\agents"},
            {"default":false,"name":"build","running":true,"session_dir":"C:\\Users\\ywr\\AppData\\Roaming\\herdr\\sessions\\build","connection_error":""}
        ]}"""
        val l = MuxParsing.herdrSessions(json)!!
        val (def, agents, build) = l.sessions
        assertEquals("For an elevated server, use an administrator terminal. 拒绝访问。 (os error 5)", def.problem)
        assertFalse(def.running)
        assertFalse("连不上的不是「已停止」，不能改名", def.renamable)
        assertNull(agents.problem)
        assertTrue("反斜杠路径的 sessions\\<名> 也认", agents.renamable)
        assertNull("空串不算有问题", build.problem)
        assertEquals("C:\\Users\\ywr\\AppData\\Roaming\\herdr\\sessions\\renamed", MuxService.siblingPath(agents.directory!!, "renamed"))
        assertEquals("/home/u/.config/herdr/sessions/renamed", MuxService.siblingPath("/home/u/.config/herdr/sessions/agents/", "renamed"))
    }

    // ---------- 失败分类 ----------

    @Test
    fun classifiesProbeFailures() {
        fun posix(code: Int?, out: String = "", err: String = "") = MuxShells.classify(MuxKind.Tmux, MuxShell.Posix, MuxResult(code, out, err))

        // 一、探测命令没被远端 shell 执行
        assertEquals(MuxFailure.ShellRejected, MuxShells.classify(MuxKind.Tmux, MuxShell.Posix, psRejectsTmuxProbe))
        assertEquals(MuxFailure.ShellRejected, MuxShells.classify(MuxKind.Herdr, MuxShell.Posix, psRejectsHerdrProbe))
        assertEquals("cmd.exe", MuxFailure.ShellRejected, posix(1, err = "The system cannot find the path specified.\r\n"))
        assertEquals("没有 /bin/sh", MuxFailure.ShellRejected, posix(127, err = "bash: /bin/sh: No such file or directory\n"))
        assertEquals(MuxFailure.ShellRejected, MuxShells.classify(MuxKind.Herdr, MuxShell.PowerShell, shRejectsPowerShell))

        // 二、程序不在
        assertEquals(MuxFailure.NotInstalled, posix(127, err = "Farport: tmux not found (checked PATH, Homebrew, ~/.local/bin, ~/.cargo/bin)\n"))
        assertEquals(MuxFailure.NotInstalled, MuxShells.classify(MuxKind.Tmux, MuxShell.PowerShell, winTmuxMissing))

        // 三、程序在，没有会话
        val listed = "tmux 3.6\n${MuxScripts.LIST_MARK}\n\n${MuxScripts.RC_MARK} 1\n"
        assertEquals(MuxFailure.NoSessions, posix(0, listed, "no server running on /tmp/tmux-1000/default\n"))
        val empty = "herdr 0.9.5\n${MuxScripts.LIST_MARK}\n{\"sessions\":[]}\n${MuxScripts.RC_MARK} 0\n\n${MuxWinScripts.EXIT_MARK} 0\n"
        assertEquals(MuxFailure.NoSessions, MuxShells.classify(MuxKind.Herdr, MuxShell.PowerShell, MuxResult(0, empty, "")))

        // 程序自己报错（真机：herdr 不认识的子命令，列表那步退出码 2）
        val usage = "herdr 0.9.5\n${MuxScripts.LIST_MARK}\n\n${MuxScripts.RC_MARK} 2\n\n${MuxWinScripts.EXIT_MARK} 0\n"
        assertEquals(MuxFailure.ToolError, MuxShells.classify(MuxKind.Herdr, MuxShell.PowerShell, MuxResult(0, usage, "herdr session commands:\n  herdr session list [--json]\n")))
        assertEquals(MuxFailure.ToolError, posix(3, err = "tmux: unknown option -- V\n"))

        // 列出了会话：不是失败
        assertNull(MuxShells.classify(MuxKind.Herdr, MuxShell.PowerShell, winHerdrListed))
        assertNull(posix(0, "tmux 3.6\n${MuxScripts.LIST_MARK}\nwork\t1\t0\t1\t1\n\n${MuxScripts.RC_MARK} 0\n"))
    }

    @Test
    fun serverIdentHint() {
        assertEquals(MuxShell.PowerShell, MuxShells.fromServerIdent("SSH-2.0-OpenSSH_for_Windows_9.5"))
        assertNull(MuxShells.fromServerIdent("SSH-2.0-OpenSSH_9.6p1 Ubuntu-3ubuntu13.5"))
        assertNull(MuxShells.fromServerIdent(null))
    }

    @Test
    fun failureTextNeverShowsPowerShellErrorRecords() {
        // v1.6.1 显示的是「tmux：+ FullyQualifiedErrorId : TerminatorExpectedAtEndOfString」
        for (raw in listOf(psRejectsTmuxProbe, psRejectsHerdrProbe)) {
            val msg = MuxService.failure(MuxKind.Tmux, raw.exitCode, raw.stderr).message!!
            assertEquals("tmux：退出码 1", msg)
        }
        assertTrue(MuxShells.foreignShellNoise(psRejectsTmuxProbe.stderr))
        assertTrue(MuxShells.foreignShellNoise(psRejectsHerdrProbe.stderr))
        // 工具自己的 stderr 照旧取最后一行
        assertEquals("tmux：duplicate session: work", MuxService.failure(MuxKind.Tmux, 1, "warning\nduplicate session: work\n").message)
        assertFalse(MuxShells.foreignShellNoise("no server running on /tmp/tmux-1000/default\n"))
        // 英文 PowerShell：留下的是第一行那句话，不是 + 开头的附属行
        val en = "herdr.exe : The term 'x' is not recognized as the name of a cmdlet.\nAt line:1 char:1\n+ x\n+ ~\n    + CategoryInfo          : ObjectNotFound\n    + FullyQualifiedErrorId : CommandNotFoundException\n"
        assertEquals("herdr.exe : The term 'x' is not recognized as the name of a cmdlet.", MuxService.readableLine(en))
    }

    // ---------- 方言的试错与记忆（假的远端） ----------

    /** 假的远端：按「对面是什么 shell」回应两种写法，并记下收到的每条命令。 */
    private class FakeHost(val windows: Boolean, val answer: (kind: String, script: String) -> MuxResult) : MuxExec {
        val commands = ArrayList<String>()
        override fun run(command: String, timeoutMillis: Long): MuxResult {
            commands += command
            val ps = MuxWinScripts.decode(command)
            return when {
                windows && ps == null -> MuxResult(1, "", "    + FullyQualifiedErrorId : TerminatorExpectedAtEndOfString\r\n")
                !windows && ps != null -> MuxResult(127, "", "bash: line 1: powershell: command not found\n")
                else -> (ps ?: command).let { answer(if (it.contains("herdr")) "herdr" else "tmux", it) }
            }
        }
    }

    private fun winHost() = FakeHost(windows = true) { kind, script ->
        when {
            kind == "tmux" -> winTmuxMissing
            script.contains("'session' 'list' '--json'") -> winHerdrListed
            else -> MuxResult(0, "{}\n\n${MuxWinScripts.EXIT_MARK} 0\n", "")
        }
    }

    @Test
    fun windowsHostFallsBackToPowerShellOnceAndRemembers() {
        val host = winHost()
        val memo = MuxShellMemo()
        val herdr = MuxService(MuxKind.Herdr, host, memo = memo)

        val p = herdr.probe()
        assertEquals(MuxAvailability.Available("herdr 0.9.5"), p.availability)
        assertEquals(MuxShell.PowerShell, p.shell)
        assertEquals(listOf("default"), p.listing!!.sessions.map { it.name })
        assertEquals("第一次：POSIX 被拒 → PowerShell", listOf(false, true), host.commands.map { MuxWinScripts.decode(it) != null })
        assertEquals(MuxShell.PowerShell, memo.shell)

        // 之后不再试错；同一台主机的 tmux 共用这份记忆，直接发 PowerShell 写法
        herdr.probe()
        val tmux = MuxService(MuxKind.Tmux, host, memo = memo).probe()
        assertEquals(4, host.commands.size)
        assertTrue(host.commands.drop(2).all { MuxWinScripts.decode(it) != null })
        assertEquals(MuxAvailability.Missing, tmux.availability)
        assertEquals("界面据此说「Windows 上没有 tmux」", MuxShell.PowerShell, tmux.shell)
    }

    @Test
    fun serverIdentHintSkipsTheWastedRoundTrip() {
        val host = winHost()
        val herdr = MuxService(MuxKind.Herdr, host, hint = { MuxShells.fromServerIdent("SSH-2.0-OpenSSH_for_Windows_9.5") })
        herdr.probe()
        assertEquals(1, host.commands.size)
        assertNotNull(MuxWinScripts.decode(host.commands[0]))
    }

    @Test
    fun windowsSshdWithPosixShellFallsBackToSh() {
        // 标识像 Windows，但默认 shell 是 WSL：PowerShell 写法没人认，退回 POSIX 并记住
        val host = FakeHost(windows = false) { _, _ -> MuxResult(0, "herdr 0.9.5\n${MuxScripts.LIST_MARK}\n{\"sessions\":[]}\n\n${MuxScripts.RC_MARK} 0\n", "") }
        val memo = MuxShellMemo()
        val p = MuxService(MuxKind.Herdr, host, memo = memo, hint = { MuxShell.PowerShell }).probe()
        assertEquals(MuxShell.Posix, p.shell)
        assertEquals(MuxShell.Posix, memo.shell)
        assertEquals(listOf(true, false), host.commands.map { MuxWinScripts.decode(it) != null })
    }

    @Test
    fun windowsOperationsUsePowerShellAndTheRealExitCode() {
        val host = winHost()
        val herdr = MuxService(MuxKind.Herdr, host, memo = MuxShellMemo(MuxShell.PowerShell))
        assertTrue(herdr.exists("default"))
        assertFalse(herdr.exists("nope"))

        val attach = decoded(herdr.attachCommand("default"))
        assertTrue(attach, attach.trimEnd().endsWith("& \$e 'session' 'attach' 'default'\nQ \$LASTEXITCODE"))
        // 终端里跑的那条：不写结束标记、不动控制台编码（都会落在用户屏幕上）
        assertFalse(attach, attach.contains(MuxWinScripts.EXIT_MARK))
        assertFalse(attach, attach.contains("OutputEncoding"))
        assertTrue(attach, attach.contains("function Q(\$c){exit \$c}"))
        assertTrue(decoded(herdr.attachCommand("agents", create = true)).contains("& \$e '--session' 'agents'\nQ \$LASTEXITCODE"))

        val tmux = MuxService(MuxKind.Tmux, host, memo = MuxShellMemo(MuxShell.PowerShell))
        val t = decoded(tmux.attachCommand("work", detachOthers = true))
        assertTrue(t, t.contains("& \$e '-u' 'has-session' '-t' '=work' 2>\$null"))
        assertTrue(t, t.contains("Q ${MuxScripts.GONE_EXIT}}"))
        assertTrue(t, t.contains("会话「work」已不存在"))
        assertTrue(t, t.contains("& \$e '-u' 'attach-session' '-d' '-t' '=work'\nQ \$LASTEXITCODE"))
        assertTrue(decoded(tmux.attachCommand("work", create = true, detachOthers = true)).contains("& \$e '-u' 'new-session' '-A' '-D' '-s' 'work'"))
        // tmux 不在：外层退出码是 1，按标记里的 127 报「没有安装」
        try {
            tmux.exists("work")
            fail("应当报没有安装")
        } catch (e: MuxException) {
            assertEquals("这台机器没有安装 tmux。", e.message)
        }
    }

    @Test
    fun unknownShellGetsAPlainSentence() {
        // 两种写法都不认（受限 shell、路由器的命令行）：一句人话，原始报错一个字都不带
        val host = MuxExec { command, _ ->
            if (MuxWinScripts.decode(command) == null) psRejectsTmuxProbe else MuxResult(1, "", "    + FullyQualifiedErrorId : NotAllowed\r\n")
        }
        val memo = MuxShellMemo()
        try {
            MuxService(MuxKind.Tmux, host, memo = memo).probe()
            fail("应当抛异常")
        } catch (e: MuxException) {
            assertEquals("这台主机的 shell 没有执行探测命令（需要 POSIX sh 或 Windows PowerShell），普通 shell 照常可用。", e.message)
        }
        assertNull("没探出来就不记", memo.shell)
    }

    @Test
    fun stalePowerShellMemoHealsOnTheNextCommand() {
        // 记着是 PowerShell，主机其实已经是 POSIX：这条命令没被执行 → 重新探 → 用 sh 重发
        val host = FakeHost(windows = false) { _, script ->
            if (script.contains("has-session")) MuxResult(0, "", "") else MuxResult(0, "tmux 3.6\n${MuxScripts.LIST_MARK}\n\n${MuxScripts.RC_MARK} 0\n", "")
        }
        val memo = MuxShellMemo(MuxShell.PowerShell)
        assertTrue(MuxService(MuxKind.Tmux, host, memo = memo).exists("work"))
        assertEquals(MuxShell.Posix, memo.shell)
    }

    // ---------- POSIX 主机：一个字节都没变 ----------

    @Test
    fun posixProbeCommandsAreByteForByteUnchanged() {
        // v1.6.1（main @ 7c155e9）下发的两条原文，存在 test/resources/golden/ 下
        for (kind in MuxKind.entries) {
            val golden = javaClass.getResource("/golden/posix-probe-${kind.id}.v1.6.1.txt")!!.readText()
            assertEquals(golden, MuxScripts.probe(kind))
        }
    }

    @Test
    fun posixHostStillTakesOneRoundTripWithTheSameCommands() {
        val sent = ArrayList<String>()
        var deleted = false
        val host = MuxExec { command, _ ->
            sent += command
            when {
                command.contains("has-session") -> MuxResult(if (command.contains("'=work'")) 0 else 1, "", "")
                command.contains("session delete") -> MuxResult(0, "{}", "").also { deleted = true }
                command.contains("herdr") -> {
                    val sessions = if (deleted) "" else "{\"name\":\"a\",\"running\":false}"
                    MuxResult(0, "herdr 0.9.5\n${MuxScripts.LIST_MARK}\n{\"sessions\":[$sessions]}\n\n${MuxScripts.RC_MARK} 0\n", "")
                }
                else -> MuxResult(0, "tmux 3.6\n${MuxScripts.LIST_MARK}\nwork\t1\t0\t1\t1\n\n${MuxScripts.RC_MARK} 0\n", "")
            }
        }
        val memo = MuxShellMemo()
        val tmux = MuxService(MuxKind.Tmux, host, memo = memo)
        val p = tmux.probe()
        assertEquals(MuxShell.Posix, p.shell)
        assertEquals(listOf(MuxScripts.probe(MuxKind.Tmux)), sent)
        assertEquals(MuxShell.Posix, memo.shell)

        sent.clear()
        assertTrue(tmux.exists("work"))
        assertFalse(tmux.exists("gone"))
        assertEquals(
            listOf("'=work'", "'=gone'").map { MuxScripts.wrap(MuxKind.Tmux, "${MuxScripts.tmux(null)} has-session -t $it") },
            sent,
        )
        assertEquals(MuxScripts.attach(MuxKind.Tmux, "work", detachOthers = true), tmux.attachCommand("work", detachOthers = true))

        sent.clear()
        val herdr = MuxService(MuxKind.Herdr, host, memo = memo)
        herdr.kill(MuxSession(MuxKind.Herdr, "a", running = false))
        assertEquals(MuxScripts.wrap(MuxKind.Herdr, "${MuxScripts.EXE} session delete 'a' --json"), sent[0])
        assertTrue("没有一条是 PowerShell 写法", sent.none { MuxWinScripts.decode(it) != null })
    }

    @Test
    fun posixCommandBeforeAnyProbeDoesNotProbeFirst() {
        // 方言还没探过、命令成功：和以前一样只有这一条
        val sent = ArrayList<String>()
        val host = MuxExec { command, _ ->
            sent += command
            MuxResult(0, "", "")
        }
        assertTrue(MuxService(MuxKind.Tmux, host).exists("work"))
        assertEquals(1, sent.size)
        assertTrue(sent[0].startsWith("/bin/sh -c "))
    }

    @Test
    fun posixHostWithoutBinShKeepsTheOldVerdict() {
        // 没有 /bin/sh 的机器：以前按「没装」处理（提示 + 普通 shell），现在多试一次 PowerShell 之后结论不变
        val host = MuxExec { command, _ ->
            if (MuxWinScripts.decode(command) == null) MuxResult(127, "", "bash: /bin/sh: No such file or directory\n") else shRejectsPowerShell
        }
        assertEquals(MuxAvailability.Missing, MuxService(MuxKind.Tmux, host).probe().availability)
        // 别的怪退出码照旧报 stderr 最后一行
        val odd = MuxExec { command, _ -> if (MuxWinScripts.decode(command) == null) MuxResult(2, "", "sh: 1: Syntax error\n") else shRejectsPowerShell }
        try {
            MuxService(MuxKind.Tmux, odd).probe()
            fail("应当抛异常")
        } catch (e: MuxException) {
            assertEquals("tmux：sh: 1: Syntax error", e.message)
        }
    }

    /** 真的 `/bin/sh` 跑 POSIX 探测（假的 herdr 脚本放进 PATH）：整条链路离线回归，一次往返。 */
    @Test
    fun realShRunsThePosixProbe() {
        val bin = tmp.newFolder("bin")
        File(bin, "herdr").apply {
            writeText("#!/bin/sh\ncase \"\$1\" in --version) echo 'herdr 0.9.5' ;; session) echo '{\"sessions\":[{\"name\":\"default\",\"running\":true,\"default\":true}]}' ;; esac\n")
            setExecutable(true)
        }
        var calls = 0
        val local = MuxExec { command, _ ->
            calls++
            val pb = ProcessBuilder("/bin/sh", "-c", command)
            pb.environment().apply {
                clear()
                put("PATH", "${bin.path}:/usr/bin:/bin")
                put("HOME", tmp.root.path)
            }
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val err = proc.errorStream.bufferedReader().readText()
            MuxResult(proc.waitFor(), out, err)
        }
        val herdr = MuxService(MuxKind.Herdr, local).probe()
        assertEquals(MuxAvailability.Available("herdr 0.9.5"), herdr.availability)
        assertEquals(listOf("default"), herdr.listing!!.sessions.map { it.name })
        assertTrue(herdr.listing.sessions[0].running)
        assertEquals(MuxShell.Posix, herdr.shell)
        assertEquals(1, calls)
    }
}
