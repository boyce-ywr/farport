package com.ywr.farport.ui.tabs

import androidx.compose.ui.graphics.Color
import com.ywr.farport.core.session.SessionState
import com.ywr.farport.feature.remote.RemoteState
import com.ywr.farport.feature.terminal.TerminalChromeColors
import com.ywr.farport.session.SessionRoster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 会话 Tab 方案 A 的纯逻辑（docs/design/tabs/tabs-spec.md）。 */
class TabModelTest {
    // 与 Theme.kt 的 ChromeDark / ChromeLight 相同的取值
    private val dark = TerminalChromeColors(ok = Color(0xFF3FB950), busy = Color(0xFFE0964A), error = Color(0xFFE5484D))
    private val light = TerminalChromeColors(ok = Color(0xFF1A7F37), busy = Color(0xFFB4552D), error = Color(0xFFB3261E))
    private val idleDark = Color(0xFF8B98A5)

    @Test fun `终端状态折成四态`() {
        assertEquals(SessionStatus.Connected, SessionStatuses.of(SessionState.Connected))
        assertEquals(SessionStatus.Connecting, SessionStatuses.of(SessionState.Connecting("握手")))
        assertEquals(SessionStatus.Idle, SessionStatuses.of(SessionState.Idle))
        assertEquals(SessionStatus.Disconnected, SessionStatuses.of(SessionState.Disconnected("reset")))
        assertEquals(SessionStatus.Disconnected, SessionStatuses.of(SessionState.Disconnected(null)))
        assertEquals(SessionStatus.Disconnected, SessionStatuses.of(SessionState.Closed))
    }

    @Test fun `远控状态折成四态`() {
        assertEquals(SessionStatus.Connecting, SessionStatuses.of(RemoteState.Connecting("ARD")))
        assertEquals(SessionStatus.Disconnected, SessionStatuses.of(RemoteState.Closed))
    }

    @Test fun `状态到颜色与形状：深浅两套都用 chrome token，四种形状互不相同`() {
        for (chrome in listOf(dark, light)) {
            val looks = SessionStatus.entries.associateWith { SessionStatuses.look(it, chrome, idleDark) }
            assertEquals(StatusLook(chrome.ok, StatusShape.Dot), looks[SessionStatus.Connected])
            assertEquals(StatusLook(chrome.busy, StatusShape.Target), looks[SessionStatus.Connecting])
            assertEquals(StatusLook(chrome.error, StatusShape.Cross), looks[SessionStatus.Disconnected])
            assertEquals(StatusLook(idleDark, StatusShape.Ring), looks[SessionStatus.Idle])
            // 不只靠颜色：形状一一对应
            assertEquals(SessionStatus.entries.size, looks.values.map { it.shape }.toSet().size)
        }
    }

    @Test fun `名字：别名优先，其次主机名，本机 shell 用本地名，不拼 user@host`() {
        assertEquals("prod-web", SessionLabels.base("prod-web", "10.0.3.21", "本机终端"))
        assertEquals("10.0.3.21", SessionLabels.base("  ", "10.0.3.21", "本机终端"))
        assertEquals("本机终端", SessionLabels.base(null, null, "本机终端"))
        assertEquals("deploy@x", SessionLabels.base(null, null, "本机终端", fallback = "deploy@x"))
        assertFalse(SessionLabels.base("", "nas.lan", "L").contains("@"))
    }

    @Test fun `同名会话从第二个起加序号，顺序不变`() {
        assertEquals(
            listOf("prod-web", "本机终端", "prod-web 2", "nas", "prod-web 3", "本机终端 2"),
            SessionLabels.disambiguate(listOf("prod-web", "本机终端", "prod-web", "nas", "prod-web", "本机终端")),
        )
        assertEquals(emptyList<String>(), SessionLabels.disambiguate(emptyList()))
    }

    @Test fun `溢出阈值：360dp 手机放得下 3 个，第 4 个起溢出`() {
        assertEquals(3, TabMetrics.fitCount(360))
        assertFalse(TabMetrics.overflows(360, 2))
        assertFalse(TabMetrics.overflows(360, 3))
        assertTrue(TabMetrics.overflows(360, 4))
        // 窄屏至少算一个，不出现 0
        assertEquals(1, TabMetrics.fitCount(100))
        // 一个会话不出标签条
        assertFalse(TabMetrics.showStrip(1))
        assertTrue(TabMetrics.showStrip(2))
    }

    @Test fun `600dp 起改用左栏`() {
        assertFalse(TabMetrics.useRail(411))
        assertTrue(TabMetrics.useRail(600))
        assertTrue(TabMetrics.useRail(800))
    }

    @Test fun `面板：终端 远控 文件分组，组内最近用过在前，没用过的按打开顺序排后`() {
        val items = listOf(
            PanelItem("t1", SessionKind.Terminal, recency = 1, openOrder = 0),
            PanelItem("r1", SessionKind.Remote, recency = 2, openOrder = 1),
            PanelItem("t2", SessionKind.Terminal, recency = 5, openOrder = 2),
            PanelItem("f1", SessionKind.Files, recency = null, openOrder = 3),
            PanelItem("t3", SessionKind.Terminal, recency = null, openOrder = 4),
            PanelItem("t4", SessionKind.Terminal, recency = null, openOrder = 3),
        )
        val g = SessionPanel.groups(items)
        assertEquals(listOf(SessionKind.Terminal, SessionKind.Remote, SessionKind.Files), g.map { it.kind })
        assertEquals(listOf("t2", "t1", "t4", "t3"), g[0].items.map { it.id })
        assertEquals(listOf("r1"), g[1].items.map { it.id })
        assertEquals(listOf("f1"), g[2].items.map { it.id })
    }

    @Test fun `面板：空组不出现；选中的是当前会话`() {
        val items = listOf(
            PanelItem("t1", SessionKind.Terminal, 1, 0),
            PanelItem("f1", SessionKind.Files, null, 1),
        )
        assertEquals(listOf(SessionKind.Terminal, SessionKind.Files), SessionPanel.groups(items).map { it.kind })
        assertEquals("t1", SessionPanel.selected(items, "t1"))
        assertNull(SessionPanel.selected(items, "gone"))
        assertNull(SessionPanel.selected(items, null))
        assertTrue(SessionPanel.groups(emptyList()).isEmpty())
    }

    @Test fun `长按菜单：断开才有重新连接，有主机才有编辑与复制，单会话没有关闭其他`() {
        assertEquals(
            listOf(TabMenu.Reconnect, TabMenu.EditConnection, TabMenu.CopyAddress, TabMenu.CloseOthers, TabMenu.Close),
            TabMenus.items(SessionKind.Terminal, SessionStatus.Disconnected, hasHost = true, sessionCount = 4),
        )
        assertEquals(
            listOf(TabMenu.EditConnection, TabMenu.CopyAddress, TabMenu.CloseOthers, TabMenu.Close),
            TabMenus.items(SessionKind.Remote, SessionStatus.Connected, hasHost = true, sessionCount = 2),
        )
        // 本机 shell：没有已保存主机
        assertEquals(
            listOf(TabMenu.CloseOthers, TabMenu.Close),
            TabMenus.items(SessionKind.Terminal, SessionStatus.Connecting, hasHost = false, sessionCount = 3),
        )
        assertEquals(listOf(TabMenu.Close), TabMenus.items(SessionKind.Terminal, SessionStatus.Connected, hasHost = false, sessionCount = 1))
        // 文件位置只有关闭
        assertEquals(listOf(TabMenu.Close), TabMenus.items(SessionKind.Files, SessionStatus.Idle, hasHost = true, sessionCount = 5))
    }

    @Test fun `面板排序用的名次来自会话名册：切过去就变成最近，关掉的没有名次`() {
        val roster = SessionRoster<String> { it }
        listOf("a", "b", "c").forEach(roster::add)
        roster.touch("a")
        val items = listOf("a", "b", "c").mapIndexed { i, id -> PanelItem(id, SessionKind.Terminal, roster.recency(id), i) }
        assertEquals(listOf("a", "c", "b"), SessionPanel.groups(items).single().items.map { it.id })
        roster.remove("c")
        assertNull(roster.recency("c"))
        assertNull(roster.recency("never"))
    }
}
