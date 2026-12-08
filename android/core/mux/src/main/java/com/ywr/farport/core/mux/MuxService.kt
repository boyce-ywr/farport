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
 */
class MuxService(val kind: MuxKind, private val exec: MuxExec, private val socket: String? = null) {

    private fun run(command: String, timeoutMillis: Long = DEFAULT_TIMEOUT_MS): MuxResult = exec.run(MuxScripts.wrap(kind, command), timeoutMillis)

    private fun MuxResult.checked(): MuxResult {
        if (exitCode == MuxScripts.MISSING_EXIT) throw MuxException(tx(R.string.mux_missing, kind.title))
        if (exitCode != 0) throw failure(kind, exitCode, stderr)
        return this
    }

    private val tmux get() = MuxScripts.tmux(socket)

    /** 版本 + 会话列表，一次往返。点主机时用 [MuxOpenFlow.PROBE_TIMEOUT_MS]（1.5 秒）限时，会话页用默认的 20 秒。 */
    fun probe(timeoutMillis: Long = DEFAULT_TIMEOUT_MS): MuxProbe {
        val r = exec.run(MuxScripts.probe(kind, socket), timeoutMillis)
        return MuxProbes.parse(kind, r.exitCode, r.stdout, r.stderr)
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
            val r = run("$tmux has-session -t ${MuxScripts.tmuxTarget(name)}")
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
        val r = run("$tmux new-session -d -s ${MuxScripts.quote(name)}")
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
            MuxKind.Tmux -> run("$tmux rename-session -t ${MuxScripts.tmuxTarget(session)} ${MuxScripts.quote(to)}").checked()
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
        val target = dir.trimEnd('/').substringBeforeLast('/') + "/" + to
        val from = MuxScripts.quote(dir)
        val dest = MuxScripts.quote(target)
        run("[ -d $from ] && [ -f $from/session.json ] && [ ! -e $dest ] && [ ! -L $dest ] || exit 3; mv $from $dest").checked()
    }

    /** herdr：停止会话（结束其中全部进程，保留布局，之后可恢复或重命名）。 */
    fun stop(name: String) {
        if (kind != MuxKind.Herdr) return
        run("$EXE_REF session stop ${MuxScripts.quote(name)} --json").checked()
        if (list().sessions.none { it.name == name && !it.running }) throw MuxException(tx(R.string.mux_still_running, kind.title))
    }

    /** 结束并删除会话：会话里正在运行的任务全部终止，无法撤销。herdr 运行中的先停止再删。 */
    fun kill(session: MuxSession) {
        val n = MuxScripts.quote(session.name)
        when (kind) {
            MuxKind.Tmux -> run("$tmux kill-session -t ${MuxScripts.tmuxTarget(session.name)}").checked()
            MuxKind.Herdr -> {
                if (session.running) run("$EXE_REF session stop $n --json").checked()
                run("$EXE_REF session delete $n --json").checked()
            }
        }
        if (list().sessions.any { it.name == session.name }) throw MuxException(tx(R.string.mux_still_exists, kind.title))
    }

    /** 终端里执行的接入命令，见 [MuxScripts.attach]。 */
    fun attachCommand(name: String, create: Boolean = false, detachOthers: Boolean = false): String =
        MuxScripts.attach(kind, name, create, detachOthers, socket)

    companion object {
        private const val EXE_REF = MuxScripts.EXE
        const val DEFAULT_TIMEOUT_MS = 20_000L

        /** 远端命令失败 → 给人看的一句话：stderr 最后一行（没有就报退出码）。 */
        fun failure(kind: MuxKind, exitCode: Int?, stderr: String): MuxException {
            if (exitCode == MuxScripts.MISSING_EXIT) return MuxException(tx(R.string.mux_missing, kind.title))
            val why = stderr.trim().lineSequence().lastOrNull { it.isNotBlank() }?.trim()
                ?: tx(R.string.mux_exit_code, exitCode?.toString() ?: "?")
            return MuxException(tx(R.string.mux_command_failed, kind.title, why))
        }
    }
}
