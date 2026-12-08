package com.ywr.farport.core.mux

import com.ywr.farport.core.base.tx

/**
 * 远端执行的 POSIX sh 片段。本机与远端的差异（PATH 不含 Homebrew / ~/.local/bin、没有 locale、Tab 被换成 `_`）都在这里收口。
 * 每段都先发现可执行文件，找不到时以 [MISSING_EXIT] 退出（照 macOS `MultiplexerService.script`）。所有参数都经 [quote]。
 */
object MuxScripts {
    /** 发现到的可执行文件（脚本里的 shell 变量）。 */
    const val EXE = "\"\$farport_mux_executable\""
    const val MISSING_EXIT = 127

    /** 接入时发现会话已经不在了（tmux `has-session` 失败）：以它退出，终端里留一行说明，界面据此给「新建同名 / 选别的」。 */
    const val GONE_EXIT = 86

    const val LIST_MARK = "__FARPORT_MUX_LIST__"
    const val RC_MARK = "__FARPORT_MUX_RC__"

    /** 把任意字符串变成 POSIX shell 里的一个安全参数（单引号包裹）。 */
    fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * 先发现 [kind] 的可执行文件、再执行 [command]。非登录的 exec 通道 PATH 通常不含 Homebrew、~/.local/bin 与 ~/.cargo/bin，
     * 这里**追加**而不前置：远端已有的 PATH 优先。
     */
    fun script(kind: MuxKind, command: String): String {
        val name = kind.executable
        return """
            PATH="${'$'}{PATH:-/usr/bin:/bin}:/opt/homebrew/bin:/usr/local/bin:/opt/local/bin:${'$'}HOME/.local/bin:${'$'}HOME/.cargo/bin"; export PATH
            farport_mux_executable=${'$'}(command -v $name 2>/dev/null || :)
            case "${'$'}farport_mux_executable" in /*) ;; *) farport_mux_executable= ;; esac
            if [ -z "${'$'}farport_mux_executable" ] || [ ! -x "${'$'}farport_mux_executable" ]; then
                printf '%s\n' 'Farport: $name not found (checked PATH, Homebrew, ~/.local/bin, ~/.cargo/bin)' >&2
                exit $MISSING_EXIT
            fi
        """.trimIndent() + "\n" + command
    }

    /** 交给 SSH exec 通道的整条命令：`/bin/sh -c '<script>'`（远端登录 shell 是 fish / zsh 也一样跑 POSIX sh）。 */
    fun wrap(kind: MuxKind, command: String): String = "/bin/sh -c " + quote(script(kind, command))

    /** tmux 命令前缀：`-u` 强制 UTF-8（远端没 locale 时 tmux 会把 Tab、中文换成 `_`），[socket] 非空时用 `-L` 指定独立服务器。 */
    fun tmux(socket: String?): String = "$EXE -u" + (socket?.let { " -L " + quote(it) } ?: "")

    /** tmux 的会话目标用 `=名字` 精确匹配：不带 `=` 时 `-t work` 可能前缀匹配到 `worker`。 */
    fun tmuxTarget(name: String): String = quote("=$name")

    /**
     * 一次往返完成「版本 + 会话列表」：版本行 → [LIST_MARK] → 列表输出 → `RC_MARK <列表命令的退出码>`。
     * 工具不存在时整段以 [MISSING_EXIT] 退出。由 [MuxProbes.parse] 解析。
     */
    fun probe(kind: MuxKind, socket: String? = null): String {
        val (version, list) = when (kind) {
            MuxKind.Tmux -> "$EXE -V" to "${tmux(socket)} list-sessions -F ${quote(MuxParsing.TMUX_FORMAT)}"
            MuxKind.Herdr -> "$EXE --version" to "$EXE session list --json"
        }
        return wrap(
            kind,
            """
            farport_v=${'$'}($version 2>&1) || { printf '%s\n' "${'$'}farport_v" >&2; exit 3; }
            printf '%s\n%s\n' "${'$'}farport_v" '$LIST_MARK'
            $list
            printf '\n%s %s\n' '$RC_MARK' "${'$'}?"
            """.trimIndent(),
        )
    }

    /**
     * 终端里执行的接入命令（交给带 PTY 的 exec 通道）。
     *
     * - tmux：`attach-session -t =名`。默认**共享**：其它已附着的客户端照常在线，窗口尺寸跟最近活动的客户端走
     *   （tmux 3.x 默认 `window-size latest`）；[detachOthers] = `-d`，接入的同时把其它客户端都断开（它们的终端回到 shell，
     *   会话本身不受影响），适合「电脑上忘了退出、手机上要独占全屏」。接入前先 `has-session`：会话没了以 [GONE_EXIT] 退出。
     * - herdr：[create] = `herdr --session 名`（没有就在终端里新建，有就进入）；否则 `herdr session attach 名`
     *   （已停止的会话会被恢复：布局与目录还在，原来运行的命令不会重跑）。
     *
     * 断开 SSH 只会让这个客户端离开，**会话不会被结束**；重连时同一条命令再跑一次，回到同一个会话。
     */
    fun attach(kind: MuxKind, name: String, create: Boolean = false, detachOthers: Boolean = false, socket: String? = null): String {
        val n = quote(name)
        val body = when (kind) {
            MuxKind.Tmux -> {
                val gone = quote(tx(R.string.mux_attach_gone, kind.title, name))
                "${tmux(socket)} has-session -t ${tmuxTarget(name)} 2>/dev/null || { printf '\\r\\n%s\\r\\n' $gone; exit $GONE_EXIT; }\n" +
                    "exec ${tmux(socket)} attach-session" + (if (detachOthers) " -d" else "") + " -t " + tmuxTarget(name)
            }
            MuxKind.Herdr -> if (create) "exec $EXE --session $n" else "exec $EXE session attach $n"
        }
        return wrap(kind, body)
    }
}

/** 一次探测（[MuxScripts.probe]）的结果：工具在不在、版本、会话列表（工具不可用时为 null）。 */
data class MuxProbe(val availability: MuxAvailability, val listing: MuxListing?)

object MuxProbes {
    /**
     * 解析 [MuxScripts.probe] 的结果。工具不存在 → [MuxAvailability.Missing]；版本太低 → Outdated（不列会话）；
     * tmux 的「no server running」→ 空列表。其余失败抛 [MuxException]。
     */
    fun parse(kind: MuxKind, exitCode: Int?, stdout: String, stderr: String): MuxProbe {
        if (exitCode == MuxScripts.MISSING_EXIT) return MuxProbe(MuxAvailability.Missing, null)
        if (exitCode != 0) throw MuxService.failure(kind, exitCode, stderr)
        val text = stdout.replace("\r\n", "\n")
        val mark = text.indexOf(MuxScripts.LIST_MARK)
        if (mark < 0) throw MuxService.failure(kind, exitCode, stderr)
        val versionLine = text.substring(0, mark).trim()
        val availability = availabilityOf(kind, versionLine)
        if (availability !is MuxAvailability.Available) return MuxProbe(availability, null)
        val rest = text.substring(mark + MuxScripts.LIST_MARK.length)
        val rcAt = rest.lastIndexOf(MuxScripts.RC_MARK)
        val body = if (rcAt >= 0) rest.substring(0, rcAt) else rest
        val rc = if (rcAt >= 0) rest.substring(rcAt + MuxScripts.RC_MARK.length).trim().toIntOrNull() else null
        val listing = when (kind) {
            MuxKind.Tmux -> when {
                rc == 0 -> MuxParsing.tmuxSessions(body)
                MuxParsing.tmuxNoServer(stderr) -> MuxListing(emptyList())
                else -> throw MuxService.failure(kind, rc, stderr)
            }
            MuxKind.Herdr -> if (rc == 0) MuxParsing.herdrSessions(body) ?: throw MuxService.failure(kind, rc, stderr.ifBlank { body })
            else throw MuxService.failure(kind, rc, stderr.ifBlank { body })
        }
        return MuxProbe(availability, listing)
    }

    /** 版本行 → 可用性。tmux 不设最低版本，认不出版本（自编译的 `tmux master`）也算可用。 */
    fun availabilityOf(kind: MuxKind, versionLine: String): MuxAvailability {
        val v = MuxKind.parseVersion(versionLine)
            ?: return if (kind.minimum == MuxVersion(0, 0)) MuxAvailability.Available(versionLine) else MuxAvailability.Outdated(versionLine)
        return if (kind.supports(v)) MuxAvailability.Available(versionLine) else MuxAvailability.Outdated(v.toString())
    }
}
