package com.ywr.farport.session

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/**
 * 开着的会话的名册：按打开顺序排的列表（标签条、列表页都照它画），外加「谁最近用过」。
 *
 * 关掉一个会话时由它说接下来该看哪个：**最近用过的那个**，不是最早打开的，也不是列表里相邻的。
 * 「用过」= 打开，或切过去看（[touch]）。只碰 Compose 的快照列表，不碰 Android，可离线单测；
 * 只在主线程上改。
 */
class SessionRoster<S : Any>(private val idOf: (S) -> String) {
    /** 开着的会话，按打开的先后。 */
    val open: SnapshotStateList<S> = mutableStateListOf()

    /** 用过的先后：越靠后越近。只存还开着的会话的 id。也是快照列表：列表页的「回到它」跟着变。 */
    private val recent = mutableStateListOf<String>()

    /** 关掉了 [session]；[next] 是剩下的里面最近用过的那个，一个都不剩时为 null。 */
    data class Removed<S>(val session: S, val next: S?)

    fun get(id: String): S? = open.firstOrNull { idOf(it) == id }

    /** 新开一个会话：排到列表最后，并算作刚用过。 */
    fun add(session: S) {
        open += session
        touch(idOf(session))
    }

    /** 切到 [id] 这个会话看了一眼：它成为最近用过的。不在名册里的 id 不记。 */
    fun touch(id: String) {
        if (get(id) == null) return
        recent.remove(id)
        recent += id
    }

    /** [id] 用过的先后名次：越大越近；没开着 / 没记过为 null（「全部会话」面板按它排序）。 */
    fun recency(id: String): Int? = recent.indexOf(id).takeIf { it >= 0 }

    /** [among] 这些会话里最近用过的那个（列表页「回到它」用）。 */
    fun latest(among: (S) -> Boolean = { true }): S? {
        for (i in recent.indices.reversed()) {
            val s = get(recent[i])
            if (s != null && among(s)) return s
        }
        return null
    }

    /**
     * 从名册里拿掉 [id]。已经不在了（连点两次关闭的第二下）返回 null，什么也不动——
     * 调用方据此不重复释放资源、也不再跳转一次。
     */
    fun remove(id: String): Removed<S>? {
        val session = get(id) ?: return null
        open.remove(session)
        recent.remove(id)
        return Removed(session, latest())
    }
}
