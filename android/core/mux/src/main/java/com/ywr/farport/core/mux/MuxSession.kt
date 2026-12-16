package com.ywr.farport.core.mux

import org.json.JSONObject

/**
 * 远端的一个会话。[name] 就是接入、重命名、结束时用的标识。
 * 时间都是远端给的 Unix 秒（tmux `session_created` / `session_activity`）；herdr 不报，为 0。
 */
data class MuxSession(
    val kind: MuxKind,
    val name: String,
    /** false = herdr 已停止（stopped）的会话：只能恢复（接入）、重命名或删除。tmux 的会话总是 true。 */
    val running: Boolean = true,
    val windows: Int = 0,
    /** 已附着的客户端数（tmux `session_attached`）。 */
    val attached: Int = 0,
    val createdAt: Long = 0,
    val activityAt: Long = 0,
    /** herdr 报告的会话数据目录（session_dir）。 */
    val directory: String? = null,
    /**
     * herdr 说这个会话的服务端连不上（`connection_error`）：服务端在跑，但这个账号 / 权限级别进不去。Windows 上实测的例子：
     * 服务端是另一个用户起的 →「拒绝访问。 (os error 5)」；服务端以管理员身份起、客户端不是 → 同样被拒。
     * 这时 herdr 报 `running: false`，但它不是「已停止」：接入不会恢复它，只会再报一遍同样的错。非空时原文给用户看。
     */
    val problem: String? = null,
) {
    /** 上次活动（秒）；没报活动时间就用创建时间。 */
    val lastActiveAt: Long get() = maxOf(activityAt, createdAt)

    /**
     * 能不能重命名（照 macOS）：tmux 都能；herdr 只有**已停止**、且数据目录就是 `sessions/<名>` 的会话能——
     * `default` 会话的数据在 herdr 根目录，不能改名。
     */
    val renamable: Boolean
        get() = when (kind) {
            MuxKind.Tmux -> true
            MuxKind.Herdr -> !running && problem == null && directory?.split('/', '\\')?.filter { it.isNotEmpty() }?.takeLast(2) == listOf("sessions", name)
        }
}

/** 远端有没有这个工具。 */
sealed interface MuxAvailability {
    data object Missing : MuxAvailability

    /** 版本低于 [MuxKind.minimum]；[version] 是认出来的版本（认不出时是原文）。 */
    data class Outdated(val version: String) : MuxAvailability

    /** [version] = 工具自己报的版本行（`tmux 3.6`）。 */
    data class Available(val version: String) : MuxAvailability
}

/**
 * 一次列会话的结果。[unsupported] = 远端确实有、但名字不合规（非 ASCII、含空格……）而没有列出的会话名：
 * 这些名字不安全地拼进命令，界面上只提示「另有 N 个会话请在终端里管理」。
 */
data class MuxListing(val sessions: List<MuxSession>, val unsupported: List<String> = emptyList())

/** 解析各工具的输出。纯函数，离线可测。 */
object MuxParsing {
    const val FIELD = '\t'

    /**
     * `tmux list-sessions -F` 用的格式：名称、窗口数、已附着客户端数、创建时间、最后活动时间，Tab 分隔。
     * 远端非交互 SSH 常常没有 locale，tmux 3.3 起会把格式输出里的 Tab 换成 `_`，所以命令要带 `-u`（见 [MuxScripts]）。
     */
    const val TMUX_FORMAT = "#{session_name}\t#{session_windows}\t#{session_attached}\t#{session_created}\t#{session_activity}"

    /** tmux 的 stderr 是不是「根本没有会话」（服务器没起 / socket 不存在），这时列表为空而不是出错。 */
    fun tmuxNoServer(stderr: String): Boolean =
        stderr.contains("no server running") || stderr.contains("no sessions") ||
            (stderr.contains("error connecting to") && stderr.contains("No such file"))

    /** `tmux list-sessions -F TMUX_FORMAT` 的输出。字段数不对的行丢掉；名字不合规的记进 [MuxListing.unsupported]。 */
    fun tmuxSessions(output: String): MuxListing {
        val sessions = ArrayList<MuxSession>()
        val unsupported = ArrayList<String>()
        for (raw in output.split('\n')) {
            val line = raw.removeSuffix("\r")
            if (line.isBlank()) continue
            val f = line.split(FIELD)
            if (f.size != 5) continue
            val windows = f[1].toIntOrNull() ?: continue
            val name = f[0]
            if (!MuxKind.Tmux.isValidName(name)) {
                unsupported += name
                continue
            }
            sessions += MuxSession(
                MuxKind.Tmux, name,
                windows = windows,
                attached = f[2].toIntOrNull() ?: 0,
                createdAt = f[3].toLongOrNull() ?: 0,
                activityAt = f[4].toLongOrNull() ?: 0,
            )
        }
        return MuxListing(sessions, unsupported)
    }

    /**
     * `herdr session list --json`：`{"sessions":[{"name":…,"running":…,"session_dir":…,"default":…}]}`；
     * 服务端连不上的会话另带 `connection_error`（见 [MuxSession.problem]）。
     * 不是这个形状（报错文字、旧版本）时返回 null。
     */
    fun herdrSessions(output: String): MuxListing? {
        val root = runCatching { JSONObject(output.trim()) }.getOrNull() ?: return null
        val items = root.optJSONArray("sessions") ?: return null
        val sessions = ArrayList<MuxSession>()
        val unsupported = ArrayList<String>()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            if (name.isEmpty()) continue
            if (!MuxKind.Herdr.isValidName(name)) {
                unsupported += name
                continue
            }
            sessions += MuxSession(
                MuxKind.Herdr, name,
                running = item.optBoolean("running", false),
                directory = item.optString("session_dir", "").ifEmpty { null },
                problem = item.optString("connection_error", "").trim().ifEmpty { null },
            )
        }
        return MuxListing(sessions, unsupported)
    }
}

/** 终端标签附着的会话（[kind] + 会话名）。标签关掉只是这个客户端离开，会话还在。 */
data class MuxAttachment(val kind: MuxKind, val session: String)
