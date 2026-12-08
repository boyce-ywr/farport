package com.ywr.farport.data

/**
 * 主机的「视图」（D17）：终端页、远控页、文件页看到的都是 [HostRepository.hosts] 这**同一个集合**按协议 / 能力
 * 筛出来的子集——这里只做筛选与分组，不复制、不另存任何字段。新增字段一律加在 [HostProfile] 上，三页自然都读得到。
 */
enum class RemoteFilter { All, Vnc, Rdp }

/** 一页里的分组：常用（置顶 + 用过的，按最近使用）与其余（按名字）。 */
class HostGroups(val frequent: List<HostProfile>, val others: List<HostProfile>) {
    val isEmpty: Boolean get() = frequent.isEmpty() && others.isEmpty()
}

object HostViews {
    /** 终端页：能开终端的主机（SSH）。 */
    fun terminal(hosts: List<HostProfile>): List<HostProfile> = hosts.filter { it.protocol == Protocol.Ssh }

    /** 远控页：远程桌面主机（VNC / RDP），再按 [filter] 筛。 */
    fun remote(hosts: List<HostProfile>, filter: RemoteFilter = RemoteFilter.All): List<HostProfile> = hosts.filter {
        when (filter) {
            RemoteFilter.All -> it.protocol == Protocol.Vnc || it.protocol == Protocol.Rdp
            RemoteFilter.Vnc -> it.protocol == Protocol.Vnc
            RemoteFilter.Rdp -> it.protocol == Protocol.Rdp
        }
    }

    /** 文件页的位置标签：每台能开 SFTP 的主机（SSH）。 */
    fun sftp(hosts: List<HostProfile>): List<HostProfile> = terminal(hosts)

    /** 搜索框：名字、地址、用户名里包含 [query]（不分大小写）；空串全要。 */
    fun matches(h: HostProfile, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        return h.name.contains(q, ignoreCase = true) || h.host.contains(q, ignoreCase = true) ||
            h.username.contains(q, ignoreCase = true)
    }

    /**
     * 分组：置顶的和用过的进「常用」（置顶在前，再按最近使用），其余按名字。
     * [pinned] / [lastUsed] 来自 [HostUsage]（使用记录与主机配置分开存）。
     */
    fun group(hosts: List<HostProfile>, pinned: (String) -> Boolean, lastUsed: (String) -> Long): HostGroups {
        val (frequent, others) = hosts.partition { pinned(it.id) || lastUsed(it.id) > 0 }
        return HostGroups(
            frequent.sortedWith(compareByDescending<HostProfile> { pinned(it.id) }.thenByDescending { lastUsed(it.id) }),
            others.sortedBy { it.name.ifBlank { it.host }.lowercase() },
        )
    }
}
