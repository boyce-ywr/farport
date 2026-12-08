package com.ywr.farport.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 返回栈与屏幕编码（D17）：二级页回到进来的地方，一级页交给系统退出；切语言 recreate 后屏幕原样恢复。 */
class NavTest {
    private val id = "6f1c2a1e-0d4b-4b6a-9a51-3e2f8f0c1d22"

    @Test fun `一级页返回 = 退出`() {
        assertNull(Nav.back(Screen.Main))
    }

    @Test fun `会话内返回回到列表`() {
        assertEquals(Screen.Main, Nav.back(Screen.Session("s1")))
        assertEquals(Screen.Main, Nav.back(Screen.MuxSessions("h1")))
    }

    @Test fun `编辑主机返回到进来的地方`() {
        assertEquals(Screen.Main, Nav.back(Screen.EditHost(id)))
        assertEquals(Screen.HostLibrary, Nav.back(Screen.EditHost(id, returnTo = Screen.HostLibrary)))
        assertEquals(Screen.Main, Nav.back(Screen.HostLibrary))
    }

    @Test fun `密钥库从编辑页进来就回编辑页，一路退回一级页`() {
        val edit = Screen.EditHost(id, returnTo = Screen.HostLibrary)
        var s: Screen? = Screen.Keys(edit)
        val path = mutableListOf<Screen>()
        while (s != null) {
            path += s
            s = Nav.back(s)
        }
        assertEquals(listOf(Screen.Keys(edit), edit, Screen.HostLibrary, Screen.Main), path)
    }

    @Test fun `设置下面的页回设置`() {
        assertEquals(Screen.Settings, Nav.back(Screen.Licenses))
        assertEquals(Screen.Settings, Nav.back(Screen.Permissions(firstRun = false)))
        assertEquals(Screen.Main, Nav.back(Screen.Permissions(firstRun = true)))
        assertEquals(Screen.Main, Nav.back(Screen.Settings))
    }

    @Test fun `编码解码往返（含嵌套的返回目标）`() {
        val all = listOf(
            Screen.Main,
            Screen.Session("abc"),
            Screen.MuxSessions("host-1"),
            Screen.HostLibrary,
            Screen.EditHost(null),
            Screen.EditHost(null, protocol = "Rdp"),
            Screen.EditHost(id, returnTo = Screen.HostLibrary, protocol = "Ssh"),
            Screen.Keys(),
            Screen.Keys(Screen.EditHost(id, returnTo = Screen.HostLibrary)),
            Screen.Settings,
            Screen.Licenses,
            Screen.Permissions(true),
            Screen.Permissions(false),
        )
        for (s in all) assertEquals(s, Nav.decode(Nav.encode(s)))
    }

    @Test fun `坏值回落到一级页`() {
        assertEquals(Screen.Main, Nav.decode(""))
        assertEquals(Screen.Main, Nav.decode("nonsense:1"))
        assertEquals(Screen.Main, Nav.decode("session:"))
        assertEquals(Pillar.Terminal, Nav.decodePillar(null))
        assertEquals(Pillar.Terminal, Nav.decodePillar("Garbage"))
        assertEquals(Pillar.Files, Nav.decodePillar("Files"))
    }
}
