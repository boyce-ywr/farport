package com.ywr.farport.core.mux

/**
 * SSH exec 通道背后是哪种 shell，决定探测 / 接入命令用哪种写法。
 *
 * - [Posix]：`/bin/sh -c '…'`（[MuxScripts]）。Linux、macOS、WSL、登录 shell 是 fish / zsh 的机器都走这条。
 * - [PowerShell]：`powershell -EncodedCommand …`（[MuxWinScripts]）。Windows 自带的 OpenSSH 默认 shell 是 cmd.exe，
 *   常被改成 PowerShell；这条命令在两者里都成立（Git Bash 里也能找到 powershell）。
 *
 * 把 POSIX 写法发给 PowerShell 的后果（v1.6.1 真机，Windows OpenSSH 9.5 + PowerShell 5.1）：tmux 那条引号配不上，
 * `TerminatorExpectedAtEndOfString`；herdr 那条把报错文案里的 `(checked PATH, …)` 当子表达式执行，`CommandNotFoundException`。
 */
enum class MuxShell {
    Posix,
    PowerShell,
    ;

    val other: MuxShell get() = if (this == Posix) PowerShell else Posix
}

/** 一台主机上探出来的方言：这台主机的 tmux / herdr 两个 [MuxService] 共用一份；null = 还没探过。线程安全。 */
class MuxShellMemo(@Volatile var shell: MuxShell? = null)

/** 探测 / 远端命令没成的原因。界面按这个说人话，不把远端 shell 的原始报错丢给用户。 */
enum class MuxFailure {
    /** 远端 shell 没执行我们的命令（两种写法它都不认：语法不通、受限 shell、不是 sh 也不是 PowerShell）。 */
    ShellRejected,

    /** 命令执行了，但找不到这个工具的可执行文件。 */
    NotInstalled,

    /** 工具在，只是一个会话也没有（tmux 的 `no server running` 也算）。 */
    NoSessions,

    /** 工具在，但它自己报错（版本取不到、列表命令失败、输出不认识）。 */
    ToolError,
}

object MuxShells {
    /**
     * 从 SSH 服务端标识猜方言：微软的 OpenSSH 报 `OpenSSH_for_Windows_9.5`。猜不出返回 null（先按 POSIX 试）。
     * 只是省掉第一次试错的那一个来回；猜错了（Windows 上默认 shell 配成 WSL）[MuxService.probe] 会换另一种重试。
     */
    fun fromServerIdent(ident: String?): MuxShell? =
        if (ident != null && ident.contains("windows", ignoreCase = true)) MuxShell.PowerShell else null

    /**
     * [MuxScripts.probe] 的结果是不是真的由 POSIX sh 跑出来的：正常结束（带列表标记）、版本取不到（退出码 3）、
     * 或我们自己报的「找不到」（127 且 stderr 有 `Farport:`）。别的样子（PowerShell 的解析错误、cmd 的「找不到路径」）都不算。
     */
    fun posixProbeRan(r: MuxResult): Boolean = when (r.exitCode) {
        0 -> r.stdout.contains(MuxScripts.LIST_MARK)
        3 -> true
        MuxScripts.MISSING_EXIT -> r.stderr.contains(NOT_FOUND_PREFIX)
        else -> false
    }

    /** 我们自己的「找不到可执行文件」那行 stderr 的开头（两种方言相同）。 */
    const val NOT_FOUND_PREFIX = "Farport: "

    /**
     * stderr 是不是别的 shell 在抱怨我们的命令：PowerShell 的错误记录（`FullyQualifiedErrorId` / `CategoryInfo`，这两个词不随系统语言变）、
     * CLIXML、或解码坏了的文字（中文 Windows 的 cmd / PowerShell 报错是 GBK，按 UTF-8 读出来是一串 U+FFFD）。
     * 这种文字不能给用户看。
     */
    fun foreignShellNoise(stderr: String): Boolean =
        stderr.contains("FullyQualifiedErrorId") || stderr.contains("CategoryInfo") || stderr.contains("#< CLIXML") || stderr.contains('\uFFFD')

    /**
     * 把一次探测的原始结果归类；正常列出了会话返回 null。纯函数。
     * [raw] 是 exec 通道原样给的（PowerShell 方言的还没经 [MuxWinScripts.unwrap]）。
     */
    fun classify(kind: MuxKind, shell: MuxShell, raw: MuxResult): MuxFailure? {
        val r = when (shell) {
            MuxShell.Posix -> raw.takeIf(::posixProbeRan)
            MuxShell.PowerShell -> MuxWinScripts.unwrap(raw)
        } ?: return MuxFailure.ShellRejected
        if (r.exitCode == MuxScripts.MISSING_EXIT) return MuxFailure.NotInstalled
        val probe = try {
            MuxProbes.parse(kind, r.exitCode, r.stdout, r.stderr, shell)
        } catch (_: MuxException) {
            return MuxFailure.ToolError
        }
        val listing = probe.listing ?: return null
        return if (listing.sessions.isEmpty() && listing.unsupported.isEmpty()) MuxFailure.NoSessions else null
    }
}
