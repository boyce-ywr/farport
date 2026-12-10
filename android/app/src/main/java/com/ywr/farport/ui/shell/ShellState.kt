package com.ywr.farport.ui.shell

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import com.ywr.farport.data.RemoteFilter

/**
 * 四个一级页各自的界面状态：当前是哪一页、每页的滚动位置、终端 / 远控页的搜索词、远控页的类型筛选、文件页选中的位置。
 * 切页不丢（四页共用一个持有者，不随页面离开组合而销毁）；切语言 recreate 后由 [Saver] 恢复。
 */
class ShellUiState(
    pillar: Pillar = Pillar.Terminal,
    terminalQuery: String = "",
    remoteQuery: String = "",
    remoteFilter: RemoteFilter = RemoteFilter.All,
    /** 文件页的位置：`local`、`tree:<uri>`、`sftp:<主机 id>`；空 = 还没选过（默认本机）。 */
    filesLocation: String = "",
    scroll: Map<Pillar, Pair<Int, Int>> = emptyMap(),
    lastFeature: Pillar = Pillar.Terminal,
) {
    private var current by mutableStateOf(pillar)

    /** 上一次所在的功能页（终端 / 远控 / 文件）：在「设置」按返回键回到这里。切到功能页时跟着变，切到「设置」时不变。 */
    var lastFeature: Pillar = if (pillar.isFeature) pillar else lastFeature
        private set

    /** 当前一级页。 */
    var pillar: Pillar
        get() = current
        set(value) {
            current = value
            if (value.isFeature) lastFeature = value
        }

    var terminalQuery by mutableStateOf(terminalQuery)
    var remoteQuery by mutableStateOf(remoteQuery)
    var remoteFilter by mutableStateOf(remoteFilter)
    var filesLocation by mutableStateOf(filesLocation)

    /** 每页一个列表状态；切页时页面离开组合，但滚动位置留在这里。 */
    val lists: Map<Pillar, LazyListState> = Pillar.entries.associateWith { p ->
        val (index, offset) = scroll[p] ?: (0 to 0)
        LazyListState(index, offset)
    }

    fun list(p: Pillar): LazyListState = lists.getValue(p)

    companion object {
        /**
         * 存成一串基本类型（Bundle 能装）：页 + 三个字符串 + 筛选 + 每页 (index, offset) + 上一次所在的功能页。
         * 后加的字段只往后面接：三页时代的存档（少两格滚动位置、没有最后一格）照样能读，缺的回落默认值。
         */
        fun save(s: ShellUiState): List<Any> = buildList {
            add(s.pillar.name)
            add(s.terminalQuery)
            add(s.remoteQuery)
            add(s.remoteFilter.name)
            add(s.filesLocation)
            for (p in Pillar.entries) {
                val l = s.list(p)
                add(l.firstVisibleItemIndex)
                add(l.firstVisibleItemScrollOffset)
            }
            add(s.lastFeature.name)
        }

        fun restore(v: List<*>): ShellUiState {
            fun str(i: Int) = v.getOrNull(i) as? String ?: ""
            fun int(i: Int) = v.getOrNull(i) as? Int ?: 0
            return ShellUiState(
                pillar = Nav.decodePillar(str(0)),
                terminalQuery = str(1),
                remoteQuery = str(2),
                remoteFilter = RemoteFilter.entries.firstOrNull { it.name == str(3) } ?: RemoteFilter.All,
                filesLocation = str(4),
                scroll = Pillar.entries.mapIndexed { i, p -> p to (int(5 + i * 2) to int(6 + i * 2)) }.toMap(),
                lastFeature = Nav.decodePillar(str(5 + Pillar.entries.size * 2)).takeIf { it.isFeature } ?: Pillar.Terminal,
            )
        }

        val Saver: Saver<ShellUiState, Any> = Saver(save = { save(it) }, restore = { restore(it as List<*>) })
    }
}
