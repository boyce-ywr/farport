package com.ywr.farport.ui.tabs

import androidx.compose.ui.graphics.Color
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.feature.remote.RemoteState
import com.ywr.farport.feature.terminal.TerminalChromeColors

/*
 * 会话 Tab（方案 A「安静标签」，docs/design/tabs/tabs-spec.md）里不碰界面的那一半：
 * 类型、状态、名字、溢出阈值、面板排序、长按菜单项。全是纯函数，单测直接跑。
 */

/** 会话的类型：决定图标，也决定在「全部会话」面板里进哪一组（组的先后就是枚举顺序）。 */
enum class SessionKind { Terminal, Remote, Files }

/** 标签上的四种状态。Terminal 的 [SessionState] 与远控的 [RemoteState] 都折成它。 */
enum class SessionStatus { Connected, Connecting, Disconnected, Idle }

/** 状态标记的形状：只看形状也分得清四态（色盲 / 灰度下）。 */
enum class StatusShape {
    /** 实心圆 ●：已连接 */
    Dot,

    /** 空心环 + 中心点 ◉：连接中 */
    Target,

    /** 叉 ×：已断开 */
    Cross,

    /** 空心环 ○：空闲 */
    Ring,
}

/** 状态标记怎么画：颜色 + 形状。 */
data class StatusLook(val color: Color, val shape: StatusShape)

object SessionStatuses {
    fun of(state: SessionState): SessionStatus = when (state) {
        SessionState.Connected -> SessionStatus.Connected
        is SessionState.Connecting -> SessionStatus.Connecting
        SessionState.Idle -> SessionStatus.Idle
        is SessionState.Disconnected, SessionState.Closed -> SessionStatus.Disconnected
    }

    fun of(state: RemoteState): SessionStatus = when (state) {
        is RemoteState.Connected -> SessionStatus.Connected
        is RemoteState.Connecting -> SessionStatus.Connecting
        is RemoteState.Disconnected, RemoteState.Closed -> SessionStatus.Disconnected
    }

    /** 颜色只用现有 token：状态色取 [chrome]（ChromeDark / ChromeLight），空闲用 [idle]（`onSurfaceVariant`）。 */
    fun look(status: SessionStatus, chrome: TerminalChromeColors, idle: Color): StatusLook = when (status) {
        SessionStatus.Connected -> StatusLook(chrome.ok, StatusShape.Dot)
        SessionStatus.Connecting -> StatusLook(chrome.busy, StatusShape.Target)
        SessionStatus.Disconnected -> StatusLook(chrome.error, StatusShape.Cross)
        SessionStatus.Idle -> StatusLook(idle, StatusShape.Ring)
    }
}

object SessionLabels {
    /**
     * 标签上的名字：别名 → 主机名 → [localName]（本机 shell）。不拼 `user@host`、不带端口——那些只在会话头第二行与面板元信息里出现。
     * [alias] / [host] 是已保存主机的 `name` / `host`；没有已保存主机时两个都是 null。
     */
    fun base(alias: String?, host: String?, localName: String, fallback: String? = null): String =
        alias?.trim()?.takeIf { it.isNotEmpty() }
            ?: host?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallback?.trim()?.takeIf { it.isNotEmpty() }
            ?: localName

    /** 同名的会话按出现顺序从第 2 个起加序号：`prod-web`、`prod-web 2`、`prod-web 3`。保持原顺序。 */
    fun disambiguate(names: List<String>): List<String> {
        val seen = HashMap<String, Int>()
        return names.map { n ->
            val k = (seen[n] ?: 0) + 1
            seen[n] = k
            if (k == 1) n else "$n $k"
        }
    }
}

/** 标签条的尺寸与溢出阈值（单位 dp，和 tabs-spec.md 方案 A 的表一致）。 */
object TabMetrics {
    const val STRIP_HEIGHT = 48
    const val TAB_MIN_WIDTH = 88
    const val TAB_MAX_WIDTH = 168
    const val ALL_BUTTON_WIDTH = 52

    /** 窗口宽到这个值（含手机横屏）就改用左栏。 */
    const val RAIL_BREAKPOINT = 600
    const val RAIL_WIDTH = 208

    /** 标签条（会话数 ≥ 2 才出现）。 */
    fun showStrip(count: Int): Boolean = count >= 2

    /** 不滚动能完整放下几个标签（按最小宽算）。 */
    fun fitCount(stripWidthDp: Int): Int = ((stripWidthDp - ALL_BUTTON_WIDTH) / TAB_MIN_WIDTH).coerceAtLeast(1)

    /** 放不下了：「全部会话」上的数字改用强调色，提示还有看不到的。 */
    fun overflows(stripWidthDp: Int, count: Int): Boolean = count > fitCount(stripWidthDp)

    /** 宽屏 / 横屏改用左栏。 */
    fun useRail(windowWidthDp: Int): Boolean = windowWidthDp >= RAIL_BREAKPOINT
}

/** 「全部会话」面板里的一行要用到的东西。[recency] 越大越近用过；从没切到过 = null。 */
data class PanelItem(val id: String, val kind: SessionKind, val recency: Int?, val openOrder: Int)

/** 面板里的一组：类型 + 组内按显示顺序排好的条目。 */
data class PanelGroup(val kind: SessionKind, val items: List<PanelItem>)

object SessionPanel {
    /**
     * 分组：终端 → 远控 → 文件（[SessionKind] 的顺序），空组不出现；组内最近用过的在前，
     * 从没切到过的排在后面、按打开顺序。
     */
    fun groups(items: List<PanelItem>): List<PanelGroup> =
        SessionKind.entries.mapNotNull { kind ->
            val inKind = items.filter { it.kind == kind }
            if (inKind.isEmpty()) {
                null
            } else {
                PanelGroup(
                    kind,
                    inKind.sortedWith(
                        compareBy<PanelItem> { it.recency == null }
                            .thenByDescending { it.recency ?: Int.MIN_VALUE }
                            .thenBy { it.openOrder },
                    ),
                )
            }
        }

    /** 面板里哪一行是选中的（当前会话）：就是 [activeId]，不在面板里时没有选中行。 */
    fun selected(items: List<PanelItem>, activeId: String?): String? = items.firstOrNull { it.id == activeId }?.id
}

/** 长按菜单项（标签与面板行共用），顺序即显示顺序。 */
enum class TabMenu { Reconnect, EditConnection, CopyAddress, CloseOthers, Close }

object TabMenus {
    /**
     * 不适用的项不出现：「重新连接」只给已断开的；「编辑连接 / 复制地址」只给有已保存主机的；
     * 「关闭其他会话」要至少 2 个会话。文件位置只有「关闭」（它的连接由文件页管）。
     */
    fun items(kind: SessionKind, status: SessionStatus, hasHost: Boolean, sessionCount: Int): List<TabMenu> = buildList {
        if (kind == SessionKind.Files) {
            add(TabMenu.Close)
            return@buildList
        }
        if (status == SessionStatus.Disconnected) add(TabMenu.Reconnect)
        if (hasHost) {
            add(TabMenu.EditConnection)
            add(TabMenu.CopyAddress)
        }
        if (sessionCount >= 2) add(TabMenu.CloseOthers)
        add(TabMenu.Close)
    }
}
