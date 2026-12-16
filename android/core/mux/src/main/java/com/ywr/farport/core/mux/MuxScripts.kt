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
     * - tmux 接入：`attach-session -t =名`。默认**共享**：其它已附着的客户端照常在线，窗口尺寸跟最近活动的客户端走
     *   （tmux 3.x 默认 `window-size latest`）；[detachOthers] = `-d`（「接管会话」），接入的同时把其它客户端都断开（它们的终端回到 shell，
     *   会话本身不受影响），适合「电脑上忘了退出、手机上要独占全屏」。接入前先 `has-session`：会话没了以 [GONE_EXIT] 退出。
     * - tmux 新建（[create]）：`new-session -A -s 名`（即 `tmux new -As 名`）：有就接入、没有就建（[detachOthers] 对应 `-D`）。
     * - herdr：[create] = `herdr --session 名`（没有就在终端里新建，有就进入）；否则 `herdr session attach 名`
     *   （已停止的会话会被恢复：布局与目录还在，原来运行的命令不会重跑）。
     *
     * tmux 两种都带 [narrowStatus]：手机竖屏（几十列）下默认状态栏左边的会话名被截、右边的主机名被切掉一截，
     * 这里给会话补一套按客户端宽度切换的状态栏（只在用户没改过状态栏时，宽屏客户端看到的仍是原样）。
     *
     * 断开 SSH 只会让这个客户端离开，**会话不会被结束**；重连时同一条命令再跑一次，回到同一个会话。
     */
    fun attach(kind: MuxKind, name: String, create: Boolean = false, detachOthers: Boolean = false, socket: String? = null): String {
        val n = quote(name)
        val body = when (kind) {
            MuxKind.Tmux -> {
                val t = tmux(socket)
                val status = narrowStatus(t, name)
                if (create) {
                    status + "\nexec $t new-session -A" + (if (detachOthers) " -D" else "") + " -s $n \"\$@\""
                } else {
                    val gone = quote(tx(R.string.mux_attach_gone, kind.title, name))
                    "$t has-session -t ${tmuxTarget(name)} 2>/dev/null || { printf '\\r\\n%s\\r\\n' $gone; exit $GONE_EXIT; }\n" +
                        status + "\nexec $t attach-session" + (if (detachOthers) " -d" else "") + " -t " + tmuxTarget(name) + " \"\$@\""
                }
            }
            MuxKind.Herdr -> if (create) "exec $EXE --session $n" else "exec $EXE session attach $n"
        }
        return wrap(kind, body)
    }

    /** 客户端窄于这么多列时用 [NARROW_STATUS_RIGHT] 的短格式。tmux 默认的右侧最长 40 列，加上左侧与窗口列表，80 列以下就挤了。 */
    const val NARROW_COLUMNS = 80

    /** 左侧（`[会话名] `）的长度上限：tmux 默认 10，超过 8 个字符的会话名就被截掉；放宽到 24（会话名 ≤ 21 个字符时完整）。 */
    const val STATUS_LEFT_LENGTH = 24

    /** tmux 3.x（≥ 3.0）默认的 `status-right`：只有它没被改过时才替换。 */
    const val TMUX_DEFAULT_STATUS_RIGHT = "#{?window_bigger,[#{window_offset_x}#,#{window_offset_y}] ,}\"#{=21:pane_title}\" %H:%M %d-%b-%y"

    /** 窄客户端：窗格标题（默认是主机名）最多 16 列、超出用 `..`（ASCII：远端没有 UTF-8 locale 时 `…` 会被 tmux 换成 `_`），只带时间；宽客户端仍是默认格式。 */
    const val NARROW_STATUS_RIGHT = "#{?#{e|<:#{client_width},$NARROW_COLUMNS},#{=/16/..:pane_title} %H:%M,$TMUX_DEFAULT_STATUS_RIGHT}"

    /**
     * 给会话 [name] 补窄屏状态栏的 sh 片段：把要追加的 tmux 命令（`; set-option -t =名: …`）放进位置参数 `"$@"`，
     * 跟在 attach / new-session 后面一起执行（会话还没建出来时也能跟上）。只在这些条件都满足时才加：
     * tmux ≥ 3.2（`#{e|<:…}` 比较从 3.2 起才有）、全局值还是 tmux 默认（用户自己配过的不动）、这个会话上还没单独设过（重复接入不重复设）。
     * 设的是**会话级**选项，不碰全局与用户的配置文件；宽屏客户端按条件看到的仍是默认格式。
     */
    fun narrowStatus(tmux: String, name: String): String {
        val target = quote("=$name:")
        return """
            set --
            case "${'$'}($tmux -V 2>/dev/null)" in 'tmux 3.'[2-9]*|'tmux 3.'[1-9][0-9]*|'tmux '[4-9]*|'tmux next-'*) farport_narrow=1 ;; *) farport_narrow= ;; esac
            if [ -n "${'$'}farport_narrow" ]; then
                if [ "${'$'}($tmux start-server \; show-options -gv status-right 2>/dev/null)" = ${quote(TMUX_DEFAULT_STATUS_RIGHT)} ] && [ -z "${'$'}($tmux show-options -qv -t $target status-right 2>/dev/null)" ]; then
                    set -- "${'$'}@" ';' set-option -t $target status-right ${quote(NARROW_STATUS_RIGHT)}
                fi
                if [ "${'$'}($tmux start-server \; show-options -gv status-left-length 2>/dev/null)" = 10 ] && [ -z "${'$'}($tmux show-options -qv -t $target status-left-length 2>/dev/null)" ]; then
                    set -- "${'$'}@" ';' set-option -t $target status-left-length $STATUS_LEFT_LENGTH
                fi
            fi
        """.trimIndent()
    }
}

/**
 * 一次探测（[MuxScripts.probe] / [MuxWinScripts.probe]）的结果：工具在不在、版本、会话列表（工具不可用时为 null），
 * 以及这台主机的 exec 通道是哪种 shell（[shell]；界面据此区分「Windows 上没有 tmux」和「这台机器没装 tmux」）。
 */
data class MuxProbe(val availability: MuxAvailability, val listing: MuxListing?, val shell: MuxShell = MuxShell.Posix)

object MuxProbes {
    /**
     * 解析 [MuxScripts.probe] 的结果（PowerShell 方言的先经 [MuxWinScripts.unwrap]，形状就一样了）。
     * 工具不存在 → [MuxAvailability.Missing]；版本太低 → Outdated（不列会话）；
     * tmux 的「no server running」→ 空列表。其余失败抛 [MuxException]。
     */
    fun parse(kind: MuxKind, exitCode: Int?, stdout: String, stderr: String, shell: MuxShell = MuxShell.Posix): MuxProbe {
        if (exitCode == MuxScripts.MISSING_EXIT) return MuxProbe(MuxAvailability.Missing, null, shell)
        if (exitCode != 0) throw MuxService.failure(kind, exitCode, stderr)
        val text = stdout.replace("\r\n", "\n")
        val mark = text.indexOf(MuxScripts.LIST_MARK)
        if (mark < 0) throw MuxService.failure(kind, exitCode, stderr)
        val versionLine = text.substring(0, mark).trim()
        val availability = availabilityOf(kind, versionLine)
        if (availability !is MuxAvailability.Available) return MuxProbe(availability, null, shell)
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
        return MuxProbe(availability, listing, shell)
    }

    /** 版本行 → 可用性。tmux 不设最低版本，认不出版本（自编译的 `tmux master`）也算可用。 */
    fun availabilityOf(kind: MuxKind, versionLine: String): MuxAvailability {
        val v = MuxKind.parseVersion(versionLine)
            ?: return if (kind.minimum == MuxVersion(0, 0)) MuxAvailability.Available(versionLine) else MuxAvailability.Outdated(versionLine)
        return if (kind.supports(v)) MuxAvailability.Available(versionLine) else MuxAvailability.Outdated(v.toString())
    }
}
