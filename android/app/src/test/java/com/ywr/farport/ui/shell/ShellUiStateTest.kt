package com.ywr.farport.ui.shell

import com.ywr.farport.data.RemoteFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** 一级页的界面状态：切页不丢；存成基本类型后（recreate）原样恢复。 */
class ShellUiStateTest {
    @Test fun `切页时各页的筛选与滚动各自保留`() {
        val s = ShellUiState(scroll = mapOf(Pillar.Terminal to (12 to 30), Pillar.Remote to (3 to 0)))
        s.terminalQuery = "nas"
        s.remoteFilter = RemoteFilter.Rdp
        val terminalList = s.list(Pillar.Terminal)
        s.pillar = Pillar.Remote
        s.pillar = Pillar.Files
        s.pillar = Pillar.Terminal
        assertEquals("nas", s.terminalQuery)
        assertEquals(RemoteFilter.Rdp, s.remoteFilter)
        assertSame("列表状态是同一个对象，滚动位置不随切页丢", terminalList, s.list(Pillar.Terminal))
        assertEquals(12, s.list(Pillar.Terminal).firstVisibleItemIndex)
        assertEquals(30, s.list(Pillar.Terminal).firstVisibleItemScrollOffset)
        assertEquals(3, s.list(Pillar.Remote).firstVisibleItemIndex)
    }

    @Test fun `保存后恢复（Activity 重建）`() {
        val s = ShellUiState(
            pillar = Pillar.Files,
            terminalQuery = "web",
            remoteQuery = "win",
            remoteFilter = RemoteFilter.Vnc,
            filesLocation = "sftp:abc",
            scroll = mapOf(Pillar.Terminal to (5 to 7), Pillar.Remote to (1 to 2), Pillar.Files to (9 to 0)),
        )
        val saved = ShellUiState.save(s)
        // 只能是 Bundle 装得下的基本类型
        saved.forEach { v -> assert(v is String || v is Int) { "不能存 $v" } }
        val r = ShellUiState.restore(saved)
        assertEquals(Pillar.Files, r.pillar)
        assertEquals("web", r.terminalQuery)
        assertEquals("win", r.remoteQuery)
        assertEquals(RemoteFilter.Vnc, r.remoteFilter)
        assertEquals("sftp:abc", r.filesLocation)
        for ((p, pos) in mapOf(Pillar.Terminal to (5 to 7), Pillar.Remote to (1 to 2), Pillar.Files to (9 to 0))) {
            assertEquals(pos.first, r.list(p).firstVisibleItemIndex)
            assertEquals(pos.second, r.list(p).firstVisibleItemScrollOffset)
        }
    }

    @Test fun `残缺的存档回落默认值`() {
        val r = ShellUiState.restore(listOf("Remote"))
        assertEquals(Pillar.Remote, r.pillar)
        assertEquals("", r.terminalQuery)
        assertEquals(RemoteFilter.All, r.remoteFilter)
        assertEquals(0, r.list(Pillar.Files).firstVisibleItemIndex)
        assertEquals(Pillar.Terminal, ShellUiState.restore(emptyList<Any>()).pillar)
    }
}
