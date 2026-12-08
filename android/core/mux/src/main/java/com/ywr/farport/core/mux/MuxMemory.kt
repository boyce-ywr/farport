package com.ywr.farport.core.mux

import java.io.File

/** 某台主机上次用的会话：[kind] + [session]，[at] = 本机毫秒时间。 */
data class MuxMemo(val kind: MuxKind, val session: String, val at: Long)

/**
 * 「接着上次」的本地记忆：每台主机上次接入的会话、以及「连接时进入」用哪种多路复用器（null = 普通终端）。
 * 只存会话名与时间，不存命令或输出。落盘在 [file]（一行一条、Tab 分隔，见 [encode]）；[file] 为 null 时只在内存里（单测）。
 * 线程安全；变化后回调 [onChange]（界面据此重绘）。
 */
class MuxMemory(private val file: File?) {
    private val lock = Any()
    private val last = HashMap<String, MuxMemo>()
    private val entry = HashMap<String, MuxKind>()

    @Volatile
    var onChange: (() -> Unit)? = null

    init {
        file?.takeIf { it.isFile }?.let { f ->
            val (l, e) = decode(runCatching { f.readText() }.getOrDefault(""))
            last.putAll(l)
            entry.putAll(e)
        }
    }

    fun last(hostId: String): MuxMemo? = synchronized(lock) { last[hostId] }

    fun entry(hostId: String): MuxKind? = synchronized(lock) { entry[hostId] }

    fun remember(hostId: String, kind: MuxKind, session: String, now: Long = System.currentTimeMillis()) =
        change { last[hostId] = MuxMemo(kind, session, now) }

    fun setEntry(hostId: String, kind: MuxKind?) = change { if (kind == null) entry.remove(hostId) else entry[hostId] = kind }

    /** 会话被改名：记着的是旧名就跟着改。 */
    fun renamed(hostId: String, kind: MuxKind, from: String, to: String) = change {
        val m = last[hostId]
        if (m != null && m.kind == kind && m.session == from) last[hostId] = m.copy(session = to)
    }

    /** 会话被结束：记着的正是它就忘掉。 */
    fun ended(hostId: String, kind: MuxKind, session: String) = change {
        val m = last[hostId]
        if (m != null && m.kind == kind && m.session == session) last.remove(hostId)
    }

    /** 主机被删除。 */
    fun forgetHost(hostId: String) = change {
        last.remove(hostId)
        entry.remove(hostId)
    }

    private inline fun change(block: () -> Unit) {
        val text = synchronized(lock) {
            block()
            encode(last, entry)
        }
        file?.let { f ->
            runCatching {
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(f)) {
                    f.writeText(text)
                    tmp.delete()
                }
            }
        }
        onChange?.invoke()
    }

    companion object {
        /**
         * 文本格式（版本 1）：`last<TAB>主机id<TAB>工具<TAB>会话名<TAB>毫秒` 与 `entry<TAB>主机id<TAB>工具`。
         * 认不出的行（未来版本、坏行、名字不合规）跳过，不影响其它行。
         */
        fun encode(last: Map<String, MuxMemo>, entry: Map<String, MuxKind>): String = buildString {
            append("# farport mux v1\n")
            for ((host, m) in last.toSortedMap()) append("last\t").append(host).append('\t').append(m.kind.id).append('\t').append(m.session).append('\t').append(m.at).append('\n')
            for ((host, k) in entry.toSortedMap()) append("entry\t").append(host).append('\t').append(k.id).append('\n')
        }

        fun decode(text: String): Pair<Map<String, MuxMemo>, Map<String, MuxKind>> {
            val last = HashMap<String, MuxMemo>()
            val entry = HashMap<String, MuxKind>()
            for (line in text.lineSequence()) {
                val f = line.split('\t')
                when (f[0]) {
                    "last" -> if (f.size == 5) {
                        val kind = MuxKind.fromId(f[2]) ?: continue
                        val at = f[4].toLongOrNull() ?: continue
                        if (f[1].isNotEmpty() && kind.isValidName(f[3])) last[f[1]] = MuxMemo(kind, f[3], at)
                    }
                    "entry" -> if (f.size == 3 && f[1].isNotEmpty()) MuxKind.fromId(f[2])?.let { entry[f[1]] = it }
                }
            }
            return last to entry
        }
    }
}

/** 「继续上次的会话」该怎么走。 */
sealed interface MuxResume {
    /** 没记过，或记的工具这台机器上已经没有了。 */
    data object Nothing : MuxResume

    /** 上次的会话还在：一步接回去。 */
    data class Continue(val session: MuxSession) : MuxResume

    /** 上次的会话已经不在了（被结束 / 机器重启）：给「新建同名」或「选别的」（[others] = 现在还在的）。 */
    data class Gone(val memo: MuxMemo, val others: List<MuxSession>) : MuxResume
}

/** 「连接时进入」：没有会话先问要不要新建；只有一个直接进；多个让用户选（照 macOS 的 `PreferredTmuxConnection`）。 */
sealed interface MuxEntryPlan {
    data class AskCreate(val suggested: String) : MuxEntryPlan
    data class Attach(val session: MuxSession) : MuxEntryPlan

    /** [sessions] 已排好序（上次用的在最前）；[preselected] = 上次用的那个（还在的话）。 */
    data class Choose(val sessions: List<MuxSession>, val preselected: String?) : MuxEntryPlan
}

object MuxDecisions {
    /** [memo] 是这台主机记着的上次会话；[listing] 是刚列出来的、同一种工具的会话。 */
    fun resume(memo: MuxMemo?, listing: MuxListing?): MuxResume {
        if (memo == null || listing == null) return MuxResume.Nothing
        val same = listing.sessions.filter { it.kind == memo.kind }
        return same.firstOrNull { it.name == memo.session }?.let { MuxResume.Continue(it) } ?: MuxResume.Gone(memo, same)
    }

    /**
     * 列表的展示顺序：上次用的在最前，其余按最后活动时间从近到远（同时刻按名字）。herdr 已停止的排在运行中的后面。
     */
    fun ordered(sessions: List<MuxSession>, last: String?): List<MuxSession> =
        sessions.sortedWith(
            compareBy<MuxSession> { it.name != last }
                .thenBy { !it.running }
                .thenByDescending { it.lastActiveAt }
                .thenBy { it.name },
        )

    /** 连接时进入的决策。只看运行中的会话（herdr 已停止的要在会话页里恢复）。 */
    fun entry(sessions: List<MuxSession>, last: String?): MuxEntryPlan {
        val running = ordered(sessions.filter { it.running }, last)
        return when (running.size) {
            0 -> MuxEntryPlan.AskCreate(MuxNames.suggest(sessions.map { it.name }))
            1 -> MuxEntryPlan.Attach(running[0])
            else -> MuxEntryPlan.Choose(running, running.firstOrNull { it.name == last }?.name)
        }
    }
}
