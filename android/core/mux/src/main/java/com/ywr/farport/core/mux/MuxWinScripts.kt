package com.ywr.farport.core.mux

import com.ywr.farport.core.base.tx
import java.util.Base64

/**
 * Windows 主机上找可执行文件的一步。顺序见 [MuxWinScripts.lookups]：PATH 优先（远端自己配的说了算），
 * 然后是各工具约定的安装位置，最后才是「正在运行的同名进程是从哪儿起的」。
 */
enum class WinLookup {
    /** `%PATH%` 的每一项，依次试 `.exe` / `.cmd` / `.bat`（scoop、npm 的垫片是后两种）。 */
    Path,

    /** herdr 官方安装器：`%USERPROFILE%\.herdr\packages\standalone\current`（指向当前版本的目录联接）。 */
    HerdrCurrent,

    /** 同上的 `releases\<版本>-<平台>\`，取最近改动的那个（`current` 联接坏了 / 没建时）。 */
    HerdrReleases,

    /** `%USERPROFILE%\.cargo\bin`（cargo install）。 */
    CargoBin,

    /** `%USERPROFILE%\.local\bin`。 */
    LocalBin,

    /** `%USERPROFILE%\scoop\shims`。 */
    ScoopShims,

    /** MSYS2 默认安装位置 `%SystemDrive%\msys64\usr\bin`（tmux 没有 Windows 原生版，只有 MSYS2 / Cygwin 的）。 */
    Msys2,

    /** 正在运行的同名进程的映像路径（别的用户的进程读不到路径，自然跳过）。 */
    RunningProcess,
}

/**
 * 远端执行的 PowerShell 片段（[MuxShell.PowerShell]），与 [MuxScripts] 一一对应。2026-12-16 在 Windows OpenSSH 9.5 +
 * PowerShell 5.1（中文系统，代码页 936）上实测后定下这几条：
 *
 * - **整段脚本走 `-EncodedCommand`**（UTF-16LE 的 base64）：exec 通道那一行里只有字母数字，sshd 把它交给 PowerShell 还是
 *   cmd.exe 都不用再转义；非 ASCII 文案也不受代码页影响。
 * - **不靠退出码**：sshd 用 `powershell -c "<命令>"` 起我们的命令，里层 `exit 127` 到了外层只剩 0 / 1。
 *   结束时在 stdout 末尾写 `[EXIT_MARK] <码>`，由 [unwrap] 取回；没有这个标记 = 这段脚本没被 PowerShell 跑起来。
 * - **只用 .NET 调用，不用 cmdlet**：`Get-Command` / `Get-ChildItem` / `Sort-Object` 要加载模块，同一段探测 800 ms；
 *   换成 `[IO.File]::Exists` 这类之后 300 ms（PowerShell 自己启动 160 ms）。点主机时的探测限时只有 1.5 秒。
 * - 输出先切到无 BOM 的 UTF-8；进度信息关掉（否则 stderr 里是一段 CLIXML）。
 */
object MuxWinScripts {
    /** 发现到的可执行文件（脚本里的变量）。 */
    const val EXE = "\$e"

    const val EXIT_MARK = "__FARPORT_MUX_EXIT__"

    /** exec 通道那一行的开头；后面跟 base64。默认 shell 是 PowerShell、cmd.exe、Git Bash 都认。 */
    const val LAUNCHER = "powershell -NoLogo -NoProfile -NonInteractive -EncodedCommand "

    /** cmd.exe 一行最长 8191 个字符：整条命令要留在这以内（base64 后每个脚本字符占 2.67 个）。 */
    const val MAX_COMMAND = 8000

    /**
     * 把任意字符串变成 PowerShell 的一个单引号字面量。PowerShell 把 `‘ ’ ‚ ‛` 也当单引号，一并写两遍。
     */
    fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2).append('\'')
        for (c in s) {
            sb.append(c)
            if (c == '\'' || c in '\u2018'..'\u201B') sb.append(c)
        }
        return sb.append('\'').toString()
    }

    /** [kind] 在 Windows 上找可执行文件的顺序。 */
    fun lookups(kind: MuxKind): List<WinLookup> = when (kind) {
        MuxKind.Herdr -> listOf(
            WinLookup.Path, WinLookup.HerdrCurrent, WinLookup.HerdrReleases, WinLookup.CargoBin, WinLookup.LocalBin, WinLookup.RunningProcess,
        )
        MuxKind.Tmux -> listOf(WinLookup.Path, WinLookup.ScoopShims, WinLookup.Msys2, WinLookup.RunningProcess)
    }

    /** [step] 这一步的 PowerShell 片段：`T <路径>` 在还没找到、且文件存在时记下它（见 [script] 里的定义）。 */
    fun lookup(kind: MuxKind, step: WinLookup): String {
        val n = kind.executable
        val herdr = "\$HOME\\.herdr\\packages\\standalone"
        return when (step) {
            WinLookup.Path ->
                "foreach(\$d in \"\$env:PATH\".Split(';')){\$d=\$d.Trim().Trim('\"');if(\$d){foreach(\$x in '.exe','.cmd','.bat'){T \"\$d\\$n\$x\"}}}"
            WinLookup.HerdrCurrent -> "T \"$herdr\\current\\$n.exe\""
            WinLookup.HerdrReleases ->
                "if(-not \$e){try{\$ds=[IO.Directory]::GetDirectories(\"$herdr\\releases\");" +
                    "\$k=@(\$ds|%{[IO.Directory]::GetLastWriteTimeUtc(\$_)});[Array]::Sort(\$k,\$ds);[Array]::Reverse(\$ds);" +
                    "\$ds|%{T \"\$_\\$n.exe\"}}catch{}}"
            WinLookup.CargoBin -> "T \"\$HOME\\.cargo\\bin\\$n.exe\""
            WinLookup.LocalBin -> "T \"\$HOME\\.local\\bin\\$n.exe\""
            WinLookup.ScoopShims -> "T \"\$HOME\\scoop\\shims\\$n.exe\""
            WinLookup.Msys2 -> "T \"\$env:SystemDrive\\msys64\\usr\\bin\\$n.exe\""
            WinLookup.RunningProcess ->
                "if(-not \$e){foreach(\$p in [Diagnostics.Process]::GetProcessesByName(${quote(n)})){try{T \$p.MainModule.FileName}catch{}}}"
        }
    }

    /**
     * 先发现 [kind] 的可执行文件（放进 `$e`）、再执行 [body]。找不到：stderr 一行 `Farport: … not found`，以
     * [MuxScripts.MISSING_EXIT] 结束。[body] 里用 `Q <码>` 结束（写结束标记并退出）。
     *
     * [pty] = 这段是在终端里跑的接入命令：不动控制台编码、不写结束标记（都会出现在用户的屏幕上），`Q` 只是 `exit`。
     */
    fun script(kind: MuxKind, body: String, pty: Boolean = false): String = buildString {
        append("\$ProgressPreference='SilentlyContinue'\n")
        if (pty) {
            append("function Q(\$c){exit \$c}\n")
        } else {
            append("try{[Console]::OutputEncoding=New-Object Text.UTF8Encoding \$false}catch{}\n")
            append("function Q(\$c){[Console]::Out.Write(\"`n$EXIT_MARK \$c`n\");exit \$c}\n")
        }
        append("\$e=\$null\n")
        append("function T(\$p){if(-not \$script:e -and \$p){try{if([IO.File]::Exists(\$p)){\$script:e=\$p}}catch{}}}\n")
        for (step in lookups(kind)) append(lookup(kind, step)).append('\n')
        val missing = quote("Farport: ${kind.executable} not found (checked PATH, the usual install folders and running processes)")
        append("if(-not \$e){[Console]::Error.WriteLine($missing);Q ${MuxScripts.MISSING_EXIT}}\n")
        append(body)
    }

    /** 交给 SSH exec 通道的整条命令。 */
    fun wrap(kind: MuxKind, body: String, pty: Boolean = false): String = encode(script(kind, body, pty))

    fun encode(script: String): String = LAUNCHER + Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))

    /** [encode] 的逆运算（单测、排查用）；不是我们的命令返回 null。 */
    fun decode(command: String): String? {
        if (!command.startsWith(LAUNCHER)) return null
        return runCatching { String(Base64.getDecoder().decode(command.substring(LAUNCHER.length)), Charsets.UTF_16LE) }.getOrNull()
    }

    /** 调用发现到的可执行文件：`& $e '参数' …`（参数全部单引号字面量）。 */
    fun call(args: List<String>): String = "& $EXE" + args.joinToString("") { " " + quote(it) }

    /** 跑一条工具命令，以它的退出码结束。 */
    fun op(args: List<String>): String = call(args) + "\nQ \$LASTEXITCODE"

    /** tmux 的公共参数：`-u`，[socket] 非空时 `-L <名>`（与 [MuxScripts.tmux] 一致）。 */
    fun tmuxArgs(socket: String?): List<String> = listOf("-u") + (socket?.let { listOf("-L", it) } ?: emptyList())

    /**
     * 一次往返完成「版本 + 会话列表」，输出形状与 [MuxScripts.probe] 相同（版本行 → 列表标记 → 列表 → `RC_MARK <码>`），
     * 外加末尾的 [EXIT_MARK]。先 [unwrap] 再交给 [MuxProbes.parse]。
     */
    fun probe(kind: MuxKind, socket: String? = null): String {
        val (version, list) = when (kind) {
            MuxKind.Tmux -> listOf("-V") to tmuxArgs(socket) + listOf("list-sessions", "-F", MuxParsing.TMUX_FORMAT)
            MuxKind.Herdr -> listOf("--version") to listOf("session", "list", "--json")
        }
        return wrap(
            kind,
            """
            ${'$'}v=(${call(version)}) -join "`n"
            if(${'$'}LASTEXITCODE -ne 0){[Console]::Error.WriteLine(${'$'}v);Q 3}
            [Console]::Out.Write(${'$'}v+"`n${MuxScripts.LIST_MARK}`n")
            ${'$'}l=(${call(list)}) -join "`n"
            ${'$'}r=${'$'}LASTEXITCODE
            [Console]::Out.Write(${'$'}l+"`n${MuxScripts.RC_MARK} ${'$'}r`n")
            Q 0
            """.trimIndent(),
        )
    }

    /**
     * herdr 重命名已停止的会话：移动它的数据目录（与 POSIX 那条 `mv` 同样的前置检查，不满足以 3 结束）。
     */
    fun moveSessionDir(from: String, to: String): String = """
        ${'$'}f=${quote(from)};${'$'}t=${quote(to)}
        if(-not([IO.Directory]::Exists(${'$'}f) -and [IO.File]::Exists("${'$'}f\session.json")) -or [IO.Directory]::Exists(${'$'}t) -or [IO.File]::Exists(${'$'}t)){Q 3}
        try{[IO.Directory]::Move(${'$'}f,${'$'}t)}catch{[Console]::Error.WriteLine(${'$'}_.Exception.Message);Q 1}
        Q 0
    """.trimIndent()

    /**
     * 终端里执行的接入命令，语义同 [MuxScripts.attach]。Windows 上没有 `exec`：PowerShell 留着当父进程，工具退出后带着它的退出码结束
     * （经 sshd 那层 PowerShell 之后只剩 0 / 非 0）。tmux 不补窄屏状态栏（那段是 sh 写的，Windows 上的 tmux 只有 MSYS2 / Cygwin 版，少见）。
     */
    fun attach(kind: MuxKind, name: String, create: Boolean = false, detachOthers: Boolean = false, socket: String? = null): String {
        val body = when (kind) {
            MuxKind.Tmux -> {
                val t = tmuxArgs(socket)
                if (create) {
                    call(t + "new-session" + "-A" + (if (detachOthers) listOf("-D") else emptyList()) + listOf("-s", name))
                } else {
                    val gone = quote(tx(R.string.mux_attach_gone, kind.title, name))
                    call(t + listOf("has-session", "-t", "=$name")) + " 2>\$null\n" +
                        "if(\$LASTEXITCODE -ne 0){[Console]::Out.Write(\"`r`n\"+$gone+\"`r`n\");Q ${MuxScripts.GONE_EXIT}}\n" +
                        call(t + "attach-session" + (if (detachOthers) listOf("-d") else emptyList()) + listOf("-t", "=$name"))
                }
            }
            MuxKind.Herdr -> call(if (create) listOf("--session", name) else listOf("session", "attach", name))
        }
        return wrap(kind, body + "\nQ \$LASTEXITCODE", pty = true)
    }

    /**
     * 取回 [script] 的真实结果：退出码来自 stdout 末尾的 [EXIT_MARK]（并把它从输出里去掉），stderr 去掉 PowerShell 的 CLIXML 进度块。
     * 没有标记返回 null —— 这段脚本没被 PowerShell 跑起来（对面是 POSIX shell、PowerShell 被策略限制、被中途掐掉）。
     */
    fun unwrap(raw: MuxResult): MuxResult? {
        val out = raw.stdout.replace("\r\n", "\n").removePrefix("\uFEFF")
        val at = out.lastIndexOf(EXIT_MARK)
        if (at < 0) return null
        val code = out.substring(at + EXIT_MARK.length).trim().toIntOrNull()
        return MuxResult(code, out.substring(0, at).removeSuffix("\n"), cleanStderr(raw.stderr))
    }

    /** PowerShell 在 stdin 不是终端时会把进度记录序列化成 CLIXML 写到 stderr：整块去掉。 */
    fun cleanStderr(stderr: String): String =
        stderr.replace("\r\n", "\n").lineSequence()
            .filterNot { it.startsWith("#< CLIXML") || it.startsWith("<Objs ") }
            .joinToString("\n")
}
