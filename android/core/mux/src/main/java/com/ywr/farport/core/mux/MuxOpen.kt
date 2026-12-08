package com.ywr.farport.core.mux

/**
 * 点 SSH 主机时「用什么打开」（照 macOS 的「连接时进入」，并对齐 Haven 的主机级默认）。
 * 主机配置里存 [FollowGlobal]（默认）/ [Shell] / [Tmux] / [Herdr]；全局默认（设置 → 终端 →「打开主机时」）只取后三个。
 * [id] 是落盘用的稳定值（`hosts.json` 的 `openMode`、设置项 `open_mode`），别改。
 */
enum class OpenMode(val id: String) {
    FollowGlobal("follow"),
    Shell("shell"),
    Tmux("tmux"),
    Herdr("herdr"),
    ;

    /** 解析成实际要用的方式：[FollowGlobal] 取 [global]（[global] 自己也是 FollowGlobal 时按普通 shell）。结果不会是 FollowGlobal。 */
    fun resolve(global: OpenMode): OpenMode = when {
        this != FollowGlobal -> this
        global != FollowGlobal -> global
        else -> Shell
    }

    /** 对应的多路复用器；普通 shell / 跟随全局为 null。 */
    val kind: MuxKind?
        get() = when (this) {
            Tmux -> MuxKind.Tmux
            Herdr -> MuxKind.Herdr
            else -> null
        }

    companion object {
        /** 全局默认的出厂值。 */
        val GLOBAL_DEFAULT = Shell

        /** 全局默认能选的三项（没有「跟随全局」）。 */
        val GLOBAL_CHOICES = listOf(Shell, Tmux, Herdr)

        /** 认不出（旧版本、手改）→ [fallback]。 */
        fun fromId(id: String?, fallback: OpenMode = FollowGlobal): OpenMode = entries.firstOrNull { it.id == id } ?: fallback

        fun of(kind: MuxKind?): OpenMode = when (kind) {
            MuxKind.Tmux -> Tmux
            MuxKind.Herdr -> Herdr
            null -> Shell
        }

        /** 全局默认：只认 [GLOBAL_CHOICES]，其它（含 follow）回落到 [GLOBAL_DEFAULT]。 */
        fun globalFromId(id: String?): OpenMode = fromId(id, GLOBAL_DEFAULT).takeIf { it in GLOBAL_CHOICES } ?: GLOBAL_DEFAULT

        /**
         * 主机行右侧的小徽标：实际会用 tmux / herdr 打开时显示 `tmux` / `herdr`，普通 shell 不显示（null）。
         * 工具名不翻译。
         */
        fun badge(host: OpenMode, global: OpenMode): String? = host.resolve(global).kind?.id
    }
}

/** 点主机时那一次「列会话」的结果（App 把连接失败、超时、远端报错归到这几类）。 */
sealed interface MuxOpenProbe {
    data class Listed(val listing: MuxListing) : MuxOpenProbe

    /** 远端没有这个工具（找不到可执行文件）。 */
    data object NotInstalled : MuxOpenProbe

    /** 版本太低（herdr < 0.9）。 */
    data class Outdated(val version: String) : MuxOpenProbe

    /** SSH 连不上（地址、认证、网络、跳板）：[reason] 可直接展示。 */
    data class Unreachable(val reason: String) : MuxOpenProbe

    /** 连上了但列会话失败（超时、远端报错）：[reason] 可直接展示。 */
    data class Failed(val reason: String) : MuxOpenProbe

    companion object {
        fun of(probe: MuxProbe): MuxOpenProbe = when (val a = probe.availability) {
            MuxAvailability.Missing -> NotInstalled
            is MuxAvailability.Outdated -> Outdated(a.version)
            is MuxAvailability.Available -> Listed(probe.listing ?: MuxListing(emptyList()))
        }
    }
}

/** 点主机之后下一步做什么。 */
sealed interface MuxOpenStep {
    /** 直接接入 [session]（[why]：上次用的还在 / 只有这一个）。 */
    data class Attach(val session: MuxSession, val why: Why) : MuxOpenStep {
        enum class Why { Last, Only }
    }

    /** 多个会话：底部选择器（[sessions] 已排好序；末尾另有「新建会话」项，默认名 [suggested]）。 */
    data class Choose(val sessions: List<MuxSession>, val suggested: String) : MuxOpenStep

    /** 一个会话也没有：问「还没有 X 会话，新建一个？」，名字默认 [suggested]（可改）。 */
    data class AskCreate(val suggested: String) : MuxOpenStep

    /** 用不了：提示 [why]（[detail] 是给人看的原因），然后回退普通 shell。 */
    data class Fallback(val why: Why, val detail: String?) : MuxOpenStep {
        enum class Why { NotInstalled, Outdated, Unreachable, ListFailed }
    }
}

/**
 * 点主机（打开方式解析成 tmux / herdr）的判定顺序（owner 批准的六条之二）：
 * 列举失败 / 没装 → 提示并回退普通 shell；上次用过的会话还在 → 直接接入；只有 1 个 → 直接接入；多个 → 选择器（含新建）；
 * 0 个 → 问要不要新建（默认名 `<主机名>-1`）。只看运行中的会话（herdr 已停止的在会话页里恢复），但上次那个停了也算「还在」（接入即恢复）。
 */
object MuxOpenFlow {
    /** 点主机时列会话的限时。 */
    const val PROBE_TIMEOUT_MS = 1_500L

    /** 会话列表按主机缓存多久（连续点击不重复探测）。 */
    const val CACHE_TTL_MS = 30_000L

    fun decide(kind: MuxKind, probe: MuxOpenProbe, last: MuxMemo?, hostName: String): MuxOpenStep {
        val listing = when (probe) {
            is MuxOpenProbe.Listed -> probe.listing
            MuxOpenProbe.NotInstalled -> return MuxOpenStep.Fallback(MuxOpenStep.Fallback.Why.NotInstalled, null)
            is MuxOpenProbe.Outdated -> return MuxOpenStep.Fallback(MuxOpenStep.Fallback.Why.Outdated, probe.version)
            is MuxOpenProbe.Unreachable -> return MuxOpenStep.Fallback(MuxOpenStep.Fallback.Why.Unreachable, probe.reason)
            is MuxOpenProbe.Failed -> return MuxOpenStep.Fallback(MuxOpenStep.Fallback.Why.ListFailed, probe.reason)
        }
        val same = listing.sessions.filter { it.kind == kind }
        val lastName = last?.takeIf { it.kind == kind }?.session
        same.firstOrNull { it.name == lastName }?.let { return MuxOpenStep.Attach(it, MuxOpenStep.Attach.Why.Last) }
        val running = MuxDecisions.ordered(same.filter { it.running }, lastName)
        val suggested = MuxNames.forHost(hostName, kind, same.map { it.name } + listing.unsupported)
        return when (running.size) {
            0 -> MuxOpenStep.AskCreate(suggested)
            1 -> MuxOpenStep.Attach(running[0], MuxOpenStep.Attach.Why.Only)
            else -> MuxOpenStep.Choose(running, suggested)
        }
    }
}

/**
 * 点主机时的会话列表缓存：按（主机，工具）存最近一次**确定**的结果（列出来了 / 没装 / 版本太低），[ttlMillis] 内连续点击不再探测。
 * 连不上、超时这类一时的失败不缓存。本机接入 / 新建了会话就把它补进缓存（不然 30 秒内再点会以为还是 0 个）；
 * 会话页刷新时整份换掉；改名、结束、主机被删时作废。线程安全。
 */
class MuxListCache(private val ttlMillis: Long = MuxOpenFlow.CACHE_TTL_MS, private val clock: () -> Long = System::currentTimeMillis) {
    private class Entry(val probe: MuxOpenProbe, val at: Long)

    private val lock = Any()
    private val map = HashMap<Pair<String, MuxKind>, Entry>()

    fun get(hostId: String, kind: MuxKind): MuxOpenProbe? = synchronized(lock) {
        val key = hostId to kind
        val e = map[key] ?: return null
        if (clock() - e.at >= ttlMillis) {
            map.remove(key)
            return null
        }
        e.probe
    }

    fun put(hostId: String, kind: MuxKind, probe: MuxOpenProbe) = synchronized(lock) {
        when (probe) {
            is MuxOpenProbe.Listed, MuxOpenProbe.NotInstalled, is MuxOpenProbe.Outdated -> map[hostId to kind] = Entry(probe, clock())
            is MuxOpenProbe.Unreachable, is MuxOpenProbe.Failed -> map.remove(hostId to kind)
        }
        Unit
    }

    /** 本机刚接入 / 新建了 [name]：缓存里还没有就补上（不刷新时间戳，到期照样重新探测）。 */
    fun noteAttached(hostId: String, kind: MuxKind, name: String) = synchronized(lock) {
        val key = hostId to kind
        val e = map[key] ?: return@synchronized
        val listed = e.probe as? MuxOpenProbe.Listed ?: return@synchronized
        if (listed.listing.sessions.any { it.name == name }) return@synchronized
        val added = listed.listing.copy(sessions = listed.listing.sessions + MuxSession(kind, name))
        map[key] = Entry(MuxOpenProbe.Listed(added), e.at)
    }

    fun invalidate(hostId: String) = synchronized(lock) {
        map.keys.removeAll { it.first == hostId }
        Unit
    }

    fun clear() = synchronized(lock) { map.clear() }
}
