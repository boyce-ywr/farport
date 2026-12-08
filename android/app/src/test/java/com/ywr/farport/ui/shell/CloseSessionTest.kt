package com.ywr.farport.ui.shell

import com.ywr.farport.session.SessionRoster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「关闭会话」：只关这一个，接着切到最近用过的另一个；一个都不剩才回列表页。与返回键（留着会话回列表）是两个结果。
 *
 * 名册（[SessionRoster]）与落脚规则（[Nav.afterClose]）都是纯 Kotlin；[Shell] 按 `FarportRoot.closeSession` 的写法
 * 把两者接起来：先从名册里拿掉，拿不到（已经关过）就什么也不做，拿到了再按落脚规则换屏。
 */
class CloseSessionTest {
    private data class Fake(val id: String, val remote: Boolean = false, val hostId: String? = null)

    private class Shell {
        val roster = SessionRoster<Fake> { it.id }
        var screen: Screen = Screen.Main
        var pillar = Pillar.Terminal

        /** 释放了几次资源（每个会话只该一次）。 */
        val released = ArrayList<String>()

        fun open(s: Fake) {
            if (roster.get(s.id) == null) roster.add(s)
            view(s.id)
        }

        /** 点标签 / 从列表页点回去。 */
        fun view(id: String) {
            roster.touch(id)
            screen = Screen.Session(id)
        }

        fun back() {
            screen = Nav.back(screen) ?: Screen.Main
        }

        val guard = CloseGuard()

        /** 开机毫秒数；测试里自己拨。 */
        var now = 10_000L

        fun close(id: String) {
            if (guard.isBounce(id, now)) return
            val closed = roster.remove(id) ?: return
            released += closed.session.id
            val landing = Nav.afterClose(screen, id, if (closed.session.remote) Pillar.Remote else Pillar.Terminal, closed.next?.id)
            if (landing.screen == screen) return
            landing.pillar?.let { pillar = it }
            (landing.screen as? Screen.Session)?.let { guard.switchedTo(it.sessionId, now) }
            screen = landing.screen
        }

        /** 点页面上此刻显示的那个会话的「关闭」；[afterMs] = 距上一下过了多久。 */
        fun tapClose(afterMs: Long = 2_000) {
            now += afterMs
            (screen as? Screen.Session)?.let { close(it.sessionId) }
        }

        /** 标签条上的会话 id（一个会话时不显示标签条，但名册里仍是它）。 */
        val tabs: List<String> get() = roster.open.map { it.id }

        /** 标签条选中的那个 = 页面上显示的那个：都来自 [screen]，且必须还在名册里。 */
        val shown: String? get() = (screen as? Screen.Session)?.sessionId?.also { assertTrue("显示的会话必须还开着", it in tabs) }
    }

    private fun three() = Shell().apply {
        open(Fake("a"))
        back()
        open(Fake("b"))
        back()
        open(Fake("c"))
    }

    @Test fun `三个会话关中间那个，选中最近用过的另一个`() {
        val s = three()
        // 用过的先后：c → a → b，现在看着中间的 b
        s.view("a")
        s.view("b")
        s.close("b")
        assertEquals(listOf("a", "c"), s.tabs)
        assertEquals("最近用过的是 a，不是最后打开的 c", "a", s.shown)
    }

    @Test fun `最近用过的不是最早打开的那个`() {
        val s = three()
        // 用过的先后：a → c → b：关 b 该回 c，而不是最早打开的 a
        s.view("b")
        s.close("b")
        assertEquals("c", s.shown)
        assertEquals(listOf("a", "c"), s.tabs)
    }

    @Test fun `关到只剩一个，直接显示它`() {
        val s = three()
        s.view("b")
        s.tapClose()
        assertEquals("c", s.shown)
        s.tapClose()
        assertEquals(listOf("a"), s.tabs)
        assertEquals("a", s.shown)
    }

    @Test fun `关最后一个终端回终端页`() {
        val s = Shell()
        s.pillar = Pillar.Files
        s.open(Fake("a"))
        s.close("a")
        assertEquals(Screen.Main, s.screen)
        assertEquals(Pillar.Terminal, s.pillar)
        assertTrue("不留空标签条", s.tabs.isEmpty())
    }

    @Test fun `关最后一个远程桌面回远控页`() {
        val s = Shell()
        s.open(Fake("v", remote = true))
        s.close("v")
        assertEquals(Screen.Main, s.screen)
        assertEquals(Pillar.Remote, s.pillar)
        assertTrue(s.tabs.isEmpty())
    }

    @Test fun `三个一路关到底`() {
        val s = three()
        s.tapClose()
        assertEquals("b", s.shown)
        s.tapClose()
        assertEquals("a", s.shown)
        s.tapClose()
        assertEquals(Screen.Main, s.screen)
        assertEquals(listOf("c", "b", "a"), s.released)
    }

    @Test fun `连点两次关闭只关一个`() {
        val s = three()
        // 界面还没来得及换屏，第二下点到的还是同一个按钮：拿到的是已经关掉的那个 id
        s.close("c")
        s.close("c")
        assertEquals("第二下不能把刚切过去的 b 也关了", listOf("a", "b"), s.tabs)
        assertEquals("b", s.shown)
        assertEquals("资源只释放一次", listOf("c"), s.released)
    }

    @Test fun `已经换到下一个会话后的连点，不把新会话也关了`() {
        val s = three()
        s.tapClose()
        // 手抖的第二下：屏幕已经换成 b，点到的是 b 的「关闭」
        s.tapClose(afterMs = 120)
        assertEquals(listOf("a", "b"), s.tabs)
        assertEquals("b", s.shown)
        assertEquals(listOf("c"), s.released)
        // 看清了再点，照常关
        s.tapClose(afterMs = CloseGuard.WINDOW_MS)
        assertEquals(listOf("a"), s.tabs)
        assertEquals("a", s.shown)
    }

    @Test fun `防连点只管刚切到的那个会话`() {
        val g = CloseGuard(windowMs = 400)
        assertTrue(!g.isBounce("b", 0))
        g.switchedTo("b", nowMs = 1_000)
        assertTrue(g.isBounce("b", 1_000))
        assertTrue(g.isBounce("b", 1_399))
        assertTrue("过了窗口照常关", !g.isBounce("b", 1_400))
        assertTrue("别的会话不受影响", !g.isBounce("a", 1_001))
    }

    @Test fun `列表页里一口气关掉一台主机的所有窗口`() {
        val s = three()
        s.back()
        // 「关闭所有窗口」：同一毫秒里挨个关，没有自动切换，防连点不拦
        listOf("a", "b", "c").forEach(s::close)
        assertTrue(s.tabs.isEmpty())
        assertEquals(Screen.Main, s.screen)
        assertEquals(listOf("a", "b", "c"), s.released)
    }

    @Test fun `最后一个会话连点两次关闭`() {
        val s = Shell()
        s.open(Fake("a"))
        s.close("a")
        s.close("a")
        assertEquals(Screen.Main, s.screen)
        assertEquals(listOf("a"), s.released)
    }

    @Test fun `关闭与返回是两个结果`() {
        val back = three()
        back.back()
        assertEquals("返回：回列表", Screen.Main, back.screen)
        assertEquals("返回不关会话", listOf("a", "b", "c"), back.tabs)

        val close = three()
        close.close("c")
        assertNotEquals("关闭：还有别的会话就不回列表", Screen.Main, close.screen)
        assertEquals(listOf("a", "b"), close.tabs)
        // 关闭之后的返回键照旧回列表
        close.back()
        assertEquals(Screen.Main, close.screen)
    }

    @Test fun `在列表页的菜单里关闭，留在列表页`() {
        val s = three()
        s.back()
        s.pillar = Pillar.Remote
        s.close("b")
        assertEquals(Screen.Main, s.screen)
        assertEquals("没在看它：不替用户换页", Pillar.Remote, s.pillar)
        assertEquals(listOf("a", "c"), s.tabs)
    }

    @Test fun `关掉的不是正在看的那个，留在正在看的会话里`() {
        val s = three()
        s.close("a")
        assertEquals("c", s.shown)
        assertEquals(listOf("b", "c"), s.tabs)
    }

    @Test fun `关掉终端后最近用过的是远程桌面，就切到它`() {
        val s = Shell()
        s.open(Fake("t1"))
        s.back()
        s.open(Fake("v", remote = true))
        s.back()
        s.open(Fake("t2"))
        s.tapClose()
        assertEquals("v", s.shown)
        s.tapClose()
        assertEquals("t1", s.shown)
        assertEquals(Pillar.Terminal, s.pillar)
    }

    @Test fun `落脚规则`() {
        val b = Screen.Session("b")
        assertEquals(Nav.Landing(Screen.Session("a")), Nav.afterClose(b, "b", Pillar.Terminal, next = "a"))
        assertEquals(Nav.Landing(Screen.Main, Pillar.Terminal), Nav.afterClose(b, "b", Pillar.Terminal, next = null))
        assertEquals(Nav.Landing(Screen.Main, Pillar.Remote), Nav.afterClose(b, "b", Pillar.Remote, next = null))
        assertEquals(Nav.Landing(Screen.Main), Nav.afterClose(Screen.Main, "b", Pillar.Terminal, next = "a"))
        assertEquals(Nav.Landing(Screen.Session("c")), Nav.afterClose(Screen.Session("c"), "b", Pillar.Terminal, next = "a"))
        // 返回键的规则没变
        assertEquals(Screen.Main, Nav.back(b))
    }

    @Test fun `名册：新开的算最近用过，没开着的不记`() {
        val r = SessionRoster<Fake> { it.id }
        assertNull(r.latest())
        assertNull(r.remove("nope"))
        r.add(Fake("a"))
        r.add(Fake("b"))
        assertEquals("b", r.latest()?.id)
        r.touch("ghost")
        assertEquals("b", r.latest()?.id)
        r.touch("a")
        assertEquals("a", r.latest()?.id)
        val removed = r.remove("a")
        assertEquals("a", removed?.session?.id)
        assertEquals("b", removed?.next?.id)
        // 关掉的不再算数：再 touch 它也不会回到名册
        r.touch("a")
        assertEquals("b", r.latest()?.id)
        assertEquals(listOf("b"), r.open.map { it.id })
    }

    @Test fun `名册：每台主机最近用过的窗口`() {
        val r = SessionRoster<Fake> { it.id }
        r.add(Fake("h1-1", hostId = "h1"))
        r.add(Fake("h1-2", hostId = "h1"))
        r.add(Fake("local"))
        r.touch("h1-1")
        r.touch("local")
        assertEquals("h1-1", r.latest { it.hostId == "h1" }?.id)
        assertEquals("local", r.latest { it.hostId == null }?.id)
        assertNull(r.latest { it.hostId == "h2" })
        r.remove("h1-1")
        assertEquals("h1-2", r.latest { it.hostId == "h1" }?.id)
    }
}
