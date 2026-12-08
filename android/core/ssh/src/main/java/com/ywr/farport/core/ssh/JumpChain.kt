package com.ywr.farport.core.ssh

import com.ywr.farport.core.base.tx

/**
 * 跳板机（ProxyJump）链路的纯逻辑：每台主机最多记一个「经由哪台」的指针（`jumpHostId`），
 * 这里把指针串成「从本机出发依次经过哪些跳板」，并挡住成环与超长。只认 id，不碰网络——
 * 配置界面（下拉候选、链路预览）与连接建立（SessionManager）共用这一份规则，避免两处说法不一。
 */
object JumpChain {
    /** 一条链路上最多几台跳板（不含目标本身）：本机 → A → B → C → 目标。 */
    const val MAX_JUMPS = 3

    /**
     * [hostId] 的跳板链，**从本机这一侧开始**（第一个是本机直接连的那台，最后一个是直接连目标的那台）；
     * 没有跳板返回空表。
     *
     * @param jumpOf 某台主机经由哪台；null = 直连
     * @param exists 这个 id 还在不在（跳板可能已被删除）
     * @param nameOf 出错时给用户看的主机名
     * @throws JumpChainException 跳板不存在、成环、超过 [MAX_JUMPS] 台
     */
    fun resolve(
        hostId: String,
        jumpOf: (String) -> String?,
        exists: (String) -> Boolean = { true },
        nameOf: (String) -> String = { it },
    ): List<String> {
        val chain = ArrayDeque<String>()
        val seen = hashSetOf(hostId)
        var cur = hostId
        while (true) {
            val next = jumpOf(cur) ?: break
            if (!exists(next)) {
                throw JumpChainException(JumpChainException.Kind.Missing, hostId, tx(R.string.ssh_jump_missing, nameOf(cur)))
            }
            if (!seen.add(next)) {
                throw JumpChainException(JumpChainException.Kind.Cycle, hostId, tx(R.string.ssh_jump_cycle, nameOf(next)))
            }
            chain.addFirst(next)
            if (chain.size > MAX_JUMPS) {
                throw JumpChainException(JumpChainException.Kind.TooLong, hostId, tx(R.string.ssh_jump_too_many, MAX_JUMPS))
            }
            cur = next
        }
        return chain.toList()
    }

    /**
     * 给 [selfId] 选跳板时可以选哪些（保持 [ids] 的顺序）。排除：自己；会成环的（候选自己的链里已经有 [selfId]）；
     * 链本身已坏的；以及选了之后会让 [selfId] 或**经由 [selfId] 的主机**超过 [MAX_JUMPS] 台跳板的。
     * [selfId] 为 null 表示新建（还没有谁经由它）。
     */
    fun candidates(selfId: String?, ids: List<String>, jumpOf: (String) -> String?): List<String> {
        val known = ids.toHashSet()
        val below = if (selfId == null) 0 else depthBelow(selfId, ids, jumpOf)
        return ids.filter { c ->
            if (c == selfId) return@filter false
            val chain = runCatching { resolve(c, jumpOf, { it in known }) }.getOrNull() ?: return@filter false
            if (selfId != null && selfId in chain) return@filter false
            // 选 c 之后：self 的链 = c 的链 + c；经由 self 的主机还要再往下数 below 层
            chain.size + 1 + below <= MAX_JUMPS
        }
    }

    /** 经由 [selfId] 的主机最深有几层（没有 = 0）。遇到环就停（环由 [resolve] 报）。 */
    private fun depthBelow(selfId: String, ids: List<String>, jumpOf: (String) -> String?): Int {
        val children = ids.groupBy { jumpOf(it) }
        fun depth(id: String, seen: Set<String>): Int =
            children[id].orEmpty().filter { it !in seen }.maxOfOrNull { 1 + depth(it, seen + it) } ?: 0
        return depth(selfId, setOf(selfId))
    }
}

/** 跳板链配置有问题（不是网络问题）；[message] 可直接给用户看。 */
class JumpChainException(val kind: Kind, val hostId: String, message: String) : IllegalArgumentException(message) {
    enum class Kind { Missing, Cycle, TooLong }
}
