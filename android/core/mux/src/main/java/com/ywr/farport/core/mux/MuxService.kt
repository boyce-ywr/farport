package com.ywr.farport.core.mux

import com.ywr.farport.core.base.tx

/** 远端执行一条命令的结果（[MuxExec] 返回）。 */
class MuxResult(val exitCode: Int?, val stdout: String, val stderr: String)

/**
 * 在远端执行一条命令并等它结束（App 用 `SshConnection.exec`；单测里换成本机进程或假实现）。阻塞，别在主线程调。
 * 超过 [timeoutMillis] 没结束就抛异常（App 里是 `IOException`）。
 */
fun interface MuxExec {
    fun run(command: String, timeoutMillis: Long): MuxResult
}

/**
 * 一台主机上某种多路复用器的会话层操作（照 macOS 版 `TmuxService` + `MultiplexerService`）。
 * 全部阻塞、在调用方的后台线程上跑；失败抛 [MuxException]（消息可直接展示）。
 *
 * [socket]：tmux 的 `-L` 服务器名，null = 默认服务器（App 总是 null；集成测试用独立服务器，不碰机器上已有的会话）。
 *
 * 远端的 shell 有两种写法（[MuxShell]）：[memo] 记着这台主机探出来的是哪种（同一主机的 tmux / herdr 共用一份）；
 * 还没探过时先按 [hint]（App 给的是「SSH 服务端标识像不像 Windows」）猜，猜不出按 POSIX。[probe] 发现结果不是那种 shell
 * 跑出来的，就换另一种再试一次并记住。
 */
class MuxService(
    val kind: MuxKind,
    private val exec: MuxExec,
    private val socket: String? = null,
    private val memo: MuxShellMemo = MuxShellMemo(),
    private val hint: () -> MuxShell? = { null },
) {
    /**
     * 跑一条工具命令：[posix] 是 sh 写法（`"$exe" 参数…`），[windows] 是同一条命令在 PowerShell 里的写法（[MuxWinScripts.op]）。
     *
     * 方言已经探过就直接用。还没探过时先按 [guess] 发，不为此多跑一次探测（POSIX 主机上和以前一样只有一个来回）；
     * 只有结果没把握——POSIX 写法失败了（可能是对面的 PowerShell / cmd 在报错），或 PowerShell 写法根本没被执行——
     * 才探一次把方言定下来，定出来是另一种就用另一种重发。被 shell 拒掉的那次什么都没执行，重发不会做两遍。
     */
    private fun run(posix: String, windows: String, timeoutMillis: Long = DEFAULT_TIMEOUT_MS): MuxResult {
        val known = memo.shell
        val first = known ?: guess()
        val r = runIn(first, posix, windows, timeoutMillis)
        if (r != null && (first == MuxShell.PowerShell || known != null || r.exitCode == 0)) return r
        if (r == null) memo.shell = null
        runCatching { probe() }
        val settled = memo.shell
        val again = if (settled == null || settled == first) r else runIn(settled, posix, windows, timeoutMillis)
        return again ?: throw MuxException(tx(R.string.mux_shell_rejected))
    }

    /** 用 [shell] 的写法发一次。PowerShell 写法没被执行（没有结束标记）返回 null；执行了就顺手记下方言。 */
    private fun runIn(shell: MuxShell, posix: String, windows: String, timeoutMillis: Long): MuxResult? = when (shell) {
        MuxShell.Posix -> exec.run(MuxScripts.wrap(kind, posix), timeoutMillis)
        MuxShell.PowerShell -> MuxWinScripts.unwrap(exec.run(MuxWinScripts.wrap(kind, windows), timeoutMillis))?.also { memo.shell = shell }
    }

    /** 还没探过时先当哪种：[hint]（出错 / 说不准都算没有）→ POSIX。 */
    private fun guess(): MuxShell = runCatching(hint).getOrNull() ?: MuxShell.Posix

    /** tmux 命令（不含可执行文件）在两种方言下的写法；[args] 不带 `-u` / `-L`。 */
    private fun tmuxRun(vararg args: String, posix: String): MuxResult =
        run("$tmux $posix", MuxWinScripts.op(MuxWinScripts.tmuxArgs(socket) + args))

    /** `herdr session <verb> <名> --json` 在两种方言下的写法。 */
    private fun herdrSession(verb: String, name: String): MuxResult =
        run("$EXE_REF session $verb ${MuxScripts.quote(name)} --json", MuxWinScripts.op(listOf("session", verb, name, "--json")))

    /**
     * 这台主机的方言：记着的 → 没记就探一次（[probe] 自己会记下来）→ 探也探不出（连不上、两种都不认）按 [guess]。
     */
    fun shell(): MuxShell {
        memo.shell?.let { return it }
        runCatching { probe() }
        return memo.shell ?: guess()
    }

    private fun MuxResult.checked(): MuxResult {
        if (exitCode == MuxScripts.MISSING_EXIT) throw MuxException(tx(R.string.mux_missing, kind.title))
        if (exitCode != 0) throw failure(kind, exitCode, stderr)
        return this
    }

    private val tmux get() = MuxScripts.tmux(socket)

    /**
     * 版本 + 会话列表，一次往返。点主机时用 [MuxOpenFlow.PROBE_TIMEOUT_MS]（1.5 秒）限时，会话页用默认的 20 秒。
     *
     * 先用记着 / 猜的方言发；结果不是那种 shell 跑出来的（[MuxFailure.ShellRejected]）就换另一种再发一次（各自限时
     * [timeoutMillis]），哪种成了记哪种。两种都不认：POSIX 那次的 stderr 若是别的 shell 的报错（PowerShell 错误记录、乱码），
     * 报一句人话；否则照原来的规则解析 POSIX 那次的结果（`/bin/sh` 都没有的机器仍按「没装」处理）。
     * 超时、连接断开照旧向上抛，不换方言重试。
     */
    fun probe(timeoutMillis: Long = DEFAULT_TIMEOUT_MS): MuxProbe {
        val first = memo.shell ?: guess()
        val a = probeRaw(first, timeoutMillis)
        settle(first, a)?.let { return it }
        val b = probeRaw(first.other, timeoutMillis)
        settle(first.other, b)?.let { return it }
        memo.shell = null
        val posix = if (first == MuxShell.Posix) a else b
        if (MuxShells.foreignShellNoise(posix.stderr)) throw MuxException(tx(R.string.mux_shell_rejected))
        return MuxProbes.parse(kind, posix.exitCode, posix.stdout, posix.stderr)
    }

    private fun probeRaw(shell: MuxShell, timeoutMillis: Long): MuxResult = exec.run(
        if (shell == MuxShell.Posix) MuxScripts.probe(kind, socket) else MuxWinScripts.probe(kind, socket),
        timeoutMillis,
    )

    /** [raw] 确实是 [shell] 跑出来的：记下方言并解析（工具自己的失败照常抛 [MuxException]）；不是返回 null。 */
    private fun settle(shell: MuxShell, raw: MuxResult): MuxProbe? {
        val r = when (shell) {
            MuxShell.Posix -> raw.takeIf(MuxShells::posixProbeRan)
            MuxShell.PowerShell -> MuxWinScripts.unwrap(raw)
        } ?: return null
        memo.shell = shell
        return MuxProbes.parse(kind, r.exitCode, r.stdout, r.stderr, shell)
    }

    /** 会话列表；工具不存在 / 版本过低时抛 [MuxException]。 */
    fun list(): MuxListing {
        val p = probe()
        return when (val a = p.availability) {
            MuxAvailability.Missing -> throw MuxException(tx(R.string.mux_missing, kind.title))
            is MuxAvailability.Outdated -> throw MuxException(tx(R.string.mux_outdated, kind.title, a.version, kind.minimum.toString()))
            is MuxAvailability.Available -> p.listing ?: MuxListing(emptyList())
        }
    }

    fun exists(name: String): Boolean = when (kind) {
        MuxKind.Tmux -> {
            val r = tmuxRun("has-session", "-t", "=$name", posix = "has-session -t ${MuxScripts.tmuxTarget(name)}")
            if (r.exitCode == MuxScripts.MISSING_EXIT) throw MuxException(tx(R.string.mux_missing, kind.title))
            r.exitCode == 0
        }
        MuxKind.Herdr -> list().sessions.any { it.name == name }
    }

    /**
     * 后台新建（只有 tmux 能；herdr 要在终端里建，见 [MuxScripts.attach] 的 `create`）。
     * @throws MuxException 名字不合法、已有同名会话、远端失败
     */
    fun create(name: String) {
        kind.requireValidName(name)
        if (!kind.createsInBackground) throw MuxException(tx(R.string.mux_create_in_terminal, kind.title))
        val r = tmuxRun("new-session", "-d", "-s", name, posix = "new-session -d -s ${MuxScripts.quote(name)}")
        if (r.exitCode != 0 && r.stderr.contains("duplicate session")) throw MuxException(tx(R.string.mux_name_taken, name))
        r.checked()
    }

    /** 重命名。tmux 运行中即可改；herdr 只能改已停止的会话（移动 `sessions/<名>` 数据目录，仅在实测过的 0.9.x 上启用）。 */
    fun rename(session: String, to: String) {
        kind.requireValidName(to)
        if (to == session) return
        val current = list().sessions
        if (current.any { it.name == to }) throw MuxException(tx(R.string.mux_name_taken, to))
        val source = current.firstOrNull { it.name == session } ?: throw MuxException(tx(R.string.mux_session_gone, kind.title, session))
        when (kind) {
            MuxKind.Tmux -> tmuxRun(
                "rename-session", "-t", "=$session", to,
                posix = "rename-session -t ${MuxScripts.tmuxTarget(session)} ${MuxScripts.quote(to)}",
            ).checked()
            MuxKind.Herdr -> renameStoppedHerdr(source, to)
        }
        val after = list().sessions
        if (after.none { it.name == to } || after.any { it.name == session }) throw MuxException(tx(R.string.mux_list_not_updated, kind.title))
    }

    private fun renameStoppedHerdr(source: MuxSession, to: String) {
        if (source.running) throw MuxException(tx(R.string.mux_herdr_rename_running))
        val dir = source.directory
        if (!source.renamable || dir == null) throw MuxException(tx(R.string.mux_herdr_rename_default))
        val probe = probe().availability
        val v = (probe as? MuxAvailability.Available)?.let { MuxKind.parseVersion(it.version) }
        if (v == null || v.major != 0 || v.minor != 9) throw MuxException(tx(R.string.mux_herdr_rename_version))
        val target = siblingPath(dir, to)
        val from = MuxScripts.quote(dir)
        val dest = MuxScripts.quote(target)
        run(
            "[ -d $from ] && [ -f $from/session.json ] && [ ! -e $dest ] && [ ! -L $dest ] || exit 3; mv $from $dest",
            MuxWinScripts.moveSessionDir(dir, target),
        ).checked()
    }

    /** herdr：停止会话（结束其中全部进程，保留布局，之后可恢复或重命名）。 */
    fun stop(name: String) {
        if (kind != MuxKind.Herdr) return
        herdrSession("stop", name).checked()
        if (list().sessions.none { it.name == name && !it.running }) throw MuxException(tx(R.string.mux_still_running, kind.title))
    }

    /** 结束并删除会话：会话里正在运行的任务全部终止，无法撤销。herdr 运行中的先停止再删。 */
    fun kill(session: MuxSession) {
        when (kind) {
            MuxKind.Tmux -> tmuxRun("kill-session", "-t", "=${session.name}", posix = "kill-session -t ${MuxScripts.tmuxTarget(session.name)}").checked()
            MuxKind.Herdr -> {
                if (session.running) herdrSession("stop", session.name).checked()
                herdrSession("delete", session.name).checked()
            }
        }
        if (list().sessions.any { it.name == session.name }) throw MuxException(tx(R.string.mux_still_exists, kind.title))
    }

    /**
     * 终端里执行的接入命令，见 [MuxScripts.attach] / [MuxWinScripts.attach]。
     *
     * 方言记着就用记着的。没记（没进过会话页、直接「继续上次」）时：[hint] 不说是 Windows 就按 POSIX，不为此多跑一次探测
     * （和以前一样）；[hint] 说是 Windows 才探一次确认（Windows 的 sshd 也可能把默认 shell 配成 WSL / bash）。
     */
    fun attachCommand(name: String, create: Boolean = false, detachOthers: Boolean = false): String {
        val shell = memo.shell ?: if (guess() == MuxShell.Posix) MuxShell.Posix else shell()
        return when (shell) {
            MuxShell.Posix -> MuxScripts.attach(kind, name, create, detachOthers, socket)
            MuxShell.PowerShell -> MuxWinScripts.attach(kind, name, create, detachOthers, socket)
        }
    }

    companion object {
        private const val EXE_REF = MuxScripts.EXE
        const val DEFAULT_TIMEOUT_MS = 20_000L

        /**
         * 远端命令失败 → 给人看的一句话：stderr 最后一行（没有就报退出码）。
         * PowerShell 错误记录的附属行（`+ CategoryInfo …`、`+ FullyQualifiedErrorId …`、位置与代码回显）和解码坏了的文字不算数——
         * 那些是给写脚本的人看的，v1.6.1 把 `+ FullyQualifiedErrorId : TerminatorExpectedAtEndOfString` 原样显示给了用户。
         */
        fun failure(kind: MuxKind, exitCode: Int?, stderr: String): MuxException {
            if (exitCode == MuxScripts.MISSING_EXIT) return MuxException(tx(R.string.mux_missing, kind.title))
            val why = readableLine(stderr) ?: tx(R.string.mux_exit_code, exitCode?.toString() ?: "?")
            return MuxException(tx(R.string.mux_command_failed, kind.title, why))
        }

        /** [stderr] 里最后一行能给人看的；没有返回 null。 */
        fun readableLine(stderr: String): String? = stderr.lineSequence().map { it.trim() }.lastOrNull { line ->
            line.isNotEmpty() && !line.startsWith("+") && !line.startsWith("At line:") && !line.startsWith("#< CLIXML") &&
                !line.startsWith("<Objs ") && '\uFFFD' !in line
        }

        /** 与 [dir] 同一层、名字换成 [name] 的路径；`/` 与 Windows 的 `\\` 都认，沿用 [dir] 自己的分隔符。 */
        fun siblingPath(dir: String, name: String): String {
            val trimmed = dir.trimEnd('/', '\\')
            val cut = trimmed.lastIndexOfAny(charArrayOf('/', '\\'))
            return if (cut < 0) name else trimmed.substring(0, cut + 1) + name
        }
    }
}
