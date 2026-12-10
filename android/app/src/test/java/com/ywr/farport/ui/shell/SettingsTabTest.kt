package com.ywr.farport.ui.shell

import com.ywr.farport.data.RemoteFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置提升为一级页（D17 补充）：底栏四项、切换不丢状态、在设置按返回键回到上一次所在的功能页、recreate 后原样恢复。
 * 界面上的返回键处理就是 `Nav.backFromTab(shell.pillar, shell.lastFeature)?.let { shell.pillar = it }`，这里照着走。
 */
class SettingsTabTest {
    /** 在一级页上按一下系统返回键；返回 false = 交给系统（退到桌面）。 */
    private fun ShellUiState.pressBack(): Boolean {
        val to = Nav.backFromTab(pillar, lastFeature) ?: return false
        pillar = to
        return true
    }

    @Test fun `底栏四项，设置在最后`() {
        assertEquals(listOf(Pillar.Terminal, Pillar.Remote, Pillar.Files, Pillar.Settings), Pillar.entries.toList())
        assertEquals(listOf("Terminal", "Remote", "Files", "Settings"), Pillar.entries.map { it.name })
        assertEquals(listOf(Pillar.Terminal, Pillar.Remote, Pillar.Files), Pillar.entries.filter { it.isFeature })
        assertFalse(Pillar.Settings.isFeature)
    }

    @Test fun `四个页轮着切，每个都切得到`() {
        val s = ShellUiState()
        assertEquals(Pillar.Terminal, s.pillar)
        for (p in Pillar.entries + Pillar.entries.reversed()) {
            s.pillar = p
            assertEquals(p, s.pillar)
        }
    }

    @Test fun `在设置按返回键回到上一次所在的功能页`() {
        for (from in listOf(Pillar.Terminal, Pillar.Remote, Pillar.Files)) {
            val s = ShellUiState()
            s.pillar = from
            s.pillar = Pillar.Settings
            assertTrue("在设置按返回不退出应用", s.pressBack())
            assertEquals(from, s.pillar)
        }
    }

    @Test fun `在功能页按返回键交给系统`() {
        for (p in listOf(Pillar.Terminal, Pillar.Remote, Pillar.Files)) {
            assertNull(Nav.backFromTab(p, Pillar.Files))
            val s = ShellUiState(pillar = p)
            assertFalse(s.pressBack())
            assertEquals(p, s.pillar)
        }
    }

    @Test fun `从设置回到功能页之后再按返回才退出`() {
        val s = ShellUiState()
        s.pillar = Pillar.Remote
        s.pillar = Pillar.Settings
        assertTrue(s.pressBack())
        assertFalse("已经在远控页了，第二下交给系统", s.pressBack())
        assertEquals(Pillar.Remote, s.pillar)
    }

    @Test fun `回的是最后一次所在的功能页，不是最早的`() {
        val s = ShellUiState()
        s.pillar = Pillar.Remote
        s.pillar = Pillar.Settings
        s.pillar = Pillar.Files
        s.pillar = Pillar.Settings
        // 在设置里再点一次「设置」不改变要回的地方
        s.pillar = Pillar.Settings
        assertEquals(Pillar.Files, s.lastFeature)
        assertTrue(s.pressBack())
        assertEquals(Pillar.Files, s.pillar)
    }

    @Test fun `一上来就在设置（从没去过功能页）按返回回终端`() {
        val s = ShellUiState(pillar = Pillar.Settings)
        assertTrue(s.pressBack())
        assertEquals(Pillar.Terminal, s.pillar)
    }

    @Test fun `切到设置再切回来，功能页的滚动、筛选、路径都还在`() {
        val s = ShellUiState(
            scroll = mapOf(Pillar.Terminal to (12 to 30), Pillar.Remote to (3 to 4), Pillar.Files to (7 to 0), Pillar.Settings to (9 to 5)),
        )
        s.terminalQuery = "nas"
        s.remoteQuery = "win"
        s.remoteFilter = RemoteFilter.Rdp
        s.filesLocation = "sftp:abc"
        val lists = Pillar.entries.associateWith { s.list(it) }
        for (p in listOf(Pillar.Terminal, Pillar.Remote, Pillar.Files)) {
            s.pillar = p
            s.pillar = Pillar.Settings
            s.pillar = p
        }
        assertEquals("nas", s.terminalQuery)
        assertEquals("win", s.remoteQuery)
        assertEquals(RemoteFilter.Rdp, s.remoteFilter)
        assertEquals("sftp:abc", s.filesLocation)
        for (p in Pillar.entries) assertSame("$p 的列表状态是同一个对象", lists[p], s.list(p))
        assertEquals(12, s.list(Pillar.Terminal).firstVisibleItemIndex)
        assertEquals(30, s.list(Pillar.Terminal).firstVisibleItemScrollOffset)
        assertEquals(3, s.list(Pillar.Remote).firstVisibleItemIndex)
        assertEquals(7, s.list(Pillar.Files).firstVisibleItemIndex)
        assertEquals("设置页自己的滚动位置也留着", 9, s.list(Pillar.Settings).firstVisibleItemIndex)
    }

    @Test fun `停在设置时保存，恢复后还在设置，返回仍回原来的功能页`() {
        val s = ShellUiState(scroll = mapOf(Pillar.Files to (9 to 1), Pillar.Settings to (14 to 6)))
        s.filesLocation = "sftp:abc"
        s.pillar = Pillar.Files
        s.pillar = Pillar.Settings
        val saved = ShellUiState.save(s)
        saved.forEach { v -> assertTrue("只能存 Bundle 装得下的基本类型：$v", v is String || v is Int) }
        val r = ShellUiState.restore(saved)
        assertEquals(Pillar.Settings, r.pillar)
        assertEquals(Pillar.Files, r.lastFeature)
        assertEquals("sftp:abc", r.filesLocation)
        assertEquals(14, r.list(Pillar.Settings).firstVisibleItemIndex)
        assertEquals(6, r.list(Pillar.Settings).firstVisibleItemScrollOffset)
        assertEquals(9, r.list(Pillar.Files).firstVisibleItemIndex)
        assertTrue(r.pressBack())
        assertEquals(Pillar.Files, r.pillar)
    }

    @Test fun `每个页保存恢复后都还是它`() {
        for (p in Pillar.entries) assertEquals(p, ShellUiState.restore(ShellUiState.save(ShellUiState(pillar = p))).pillar)
    }

    @Test fun `三页时代的存档照样能读`() {
        // 旧格式：页 + 三个字符串 + 筛选 + 三页的 (index, offset)，没有设置页的滚动位置，也没有最后的「上一次所在的功能页」
        val old = listOf<Any>("Files", "web", "win", "Vnc", "sftp:abc", 5, 7, 1, 2, 9, 0)
        val r = ShellUiState.restore(old)
        assertEquals(Pillar.Files, r.pillar)
        assertEquals(Pillar.Files, r.lastFeature)
        assertEquals("web", r.terminalQuery)
        assertEquals(RemoteFilter.Vnc, r.remoteFilter)
        assertEquals(5, r.list(Pillar.Terminal).firstVisibleItemIndex)
        assertEquals(9, r.list(Pillar.Files).firstVisibleItemIndex)
        assertEquals(0, r.list(Pillar.Settings).firstVisibleItemIndex)
    }

    @Test fun `存档里「上一次所在的功能页」是坏值或设置时回落终端`() {
        val saved = ShellUiState.save(ShellUiState(pillar = Pillar.Settings)).toMutableList()
        for (bad in listOf("Settings", "Garbage", 42)) {
            saved[saved.lastIndex] = bad
            val r = ShellUiState.restore(saved)
            assertEquals(Pillar.Settings, r.pillar)
            assertEquals(Pillar.Terminal, r.lastFeature)
        }
    }

    @Test fun `关掉最后一个会话落回它那类的功能页，之后设置的返回目标跟着变`() {
        // Nav.afterClose 给出要切到的页；界面照它设 shell.pillar（即使之前停在设置）
        val s = ShellUiState()
        s.pillar = Pillar.Settings
        val landing = Nav.afterClose(Screen.Session("a"), "a", home = Pillar.Remote, next = null)
        landing.pillar?.let { s.pillar = it }
        assertEquals(Pillar.Remote, s.pillar)
        s.pillar = Pillar.Settings
        assertTrue(s.pressBack())
        assertEquals(Pillar.Remote, s.pillar)
    }
}
