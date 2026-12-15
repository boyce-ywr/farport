package com.ywr.farport.feature.terminal

import com.ywr.farport.core.session.SessionState
import com.ywr.farport.core.session.ShellOutput
import com.ywr.farport.core.session.ShellSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 键盘的开关：默认关、单击 / 顶栏按钮打开、选择条与「不再问」、收起键与返回键、偏好持久化、
 * 切会话 / 转屏 / 抽屉盖住时保持、与选择态互斥、单击不向会话写字节。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyboardToggleTest {
    /** 设置里的那两项（内存版）。换一个 [KeyboardToggle] 实例接同一份 = 应用重启。 */
    private class Prefs : KeyboardPrefs {
        override var kind = TerminalKeyboard.Panel
        override var ask = KeyboardAsk.First
    }

    private val prefs = Prefs()
    private val kb = KeyboardToggle(prefs)

    private fun dock(ime: Boolean = false) = KeyboardDock.dock(kb.phase, kb.kind, ime)

    /** 走完第一次的选择条。 */
    private fun chosen(kind: TerminalKeyboard = TerminalKeyboard.Panel, dontAsk: Boolean = true) {
        kb.open()
        kb.pick(kind, dontAsk)
    }

    // ── 默认关 ──

    @Test fun `进入会话：键盘关着，底下什么都没有，终端不收系统输入法`() {
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertFalse(kb.open)
        assertEquals(Dock.None, dock())
        assertFalse(KeyboardDock.softKeyboard(kb.phase, kb.kind))
        // 选过系统键盘的也一样：关着的时候点终端不会把系统键盘带出来
        prefs.kind = TerminalKeyboard.System
        assertEquals(Dock.None, dock())
        assertFalse(KeyboardDock.softKeyboard(kb.phase, kb.kind))
    }

    // ── 打开 + 选择条 ──

    @Test fun `第一次打开：先出选择条，「不再问」默认勾着；还没选之前不出键盘、不动偏好`() {
        kb.toggle()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        assertEquals(Dock.Chooser, dock())
        assertTrue(kb.dontAsk)
        assertFalse(KeyboardDock.softKeyboard(kb.phase, kb.kind))
        assertEquals(KeyboardAsk.First, prefs.ask)
    }

    @Test fun `选内置键盘：面板出来，之后收起再打开直接是面板，不再弹选择条`() {
        kb.open()
        kb.pick(TerminalKeyboard.Panel, dontAsk = true)
        assertEquals(KeyboardPhase.Open, kb.phase)
        assertEquals(Dock.Panel, dock())
        assertEquals(KeyboardAsk.Never, prefs.ask)
        kb.close()
        kb.open()
        assertEquals(KeyboardPhase.Open, kb.phase)
        assertEquals(Dock.Panel, dock())
    }

    @Test fun `选系统键盘：快捷键栏 + 终端收系统输入法，之后打开直接是它`() {
        chosen(TerminalKeyboard.System)
        assertEquals(Dock.KeyBar, dock())
        assertTrue(KeyboardDock.softKeyboard(kb.phase, kb.kind))
        assertEquals(TerminalKeyboard.System, prefs.kind)
        kb.close()
        assertFalse(KeyboardDock.softKeyboard(kb.phase, kb.kind))
        kb.toggle()
        assertEquals(Dock.KeyBar, dock())
    }

    @Test fun `去掉「不再问」再选：每次打开都问，选择条上记着上次的勾选`() {
        chosen(TerminalKeyboard.Panel, dontAsk = false)
        assertEquals(KeyboardAsk.Always, prefs.ask)
        assertTrue(kb.open)
        kb.close()
        kb.open()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        assertFalse(kb.dontAsk)
        // 这次勾上
        kb.pick(TerminalKeyboard.System, dontAsk = true)
        kb.close()
        kb.open()
        assertEquals(Dock.KeyBar, dock())
    }

    @Test fun `选择条不选就关掉（返回键、再点一下终端）：回到没有键盘，偏好不动，下次还问`() {
        kb.open()
        assertTrue(kb.back())
        assertEquals(KeyboardPhase.Closed, kb.phase)
        kb.toggle()
        kb.toggle()
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertEquals(KeyboardAsk.First, prefs.ask)
        kb.open()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
    }

    @Test fun `选择条已经在了：再来一次打开 · 重选都不重复弹；没在选的时候 pick 不生效`() {
        kb.open()
        kb.open()
        kb.rechoose()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        kb.cancel()
        assertEquals(KeyboardPhase.Closed, kb.phase)
        kb.pick(TerminalKeyboard.System, dontAsk = true)
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertEquals(TerminalKeyboard.Panel, prefs.kind)
    }

    // ── 长按重选 ──

    @Test fun `长按键盘按钮：选过「不再问」也弹选择条；键盘关着时取消还是关着`() {
        chosen()
        kb.close()
        kb.rechoose()
        assertEquals(Dock.Chooser, dock())
        assertTrue(kb.dontAsk)
        kb.cancel()
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertEquals(KeyboardAsk.Never, prefs.ask)
    }

    @Test fun `键盘开着时长按重选：取消后键盘还开着；换一种就换过去`() {
        chosen(TerminalKeyboard.Panel)
        kb.rechoose()
        assertEquals(Dock.Chooser, dock())
        assertTrue(kb.back())
        assertEquals(Dock.Panel, dock())
        kb.rechoose()
        kb.pick(TerminalKeyboard.System, dontAsk = true)
        assertEquals(Dock.KeyBar, dock())
        assertEquals(TerminalKeyboard.System, prefs.kind)
    }

    // ── 关闭 ──

    @Test fun `收起键、返回键、再点一下：三种都回到没有键盘`() {
        chosen()
        kb.close() // 面板上的「收起」
        assertEquals(Dock.None, dock())
        kb.open()
        assertTrue(kb.back())
        assertEquals(Dock.None, dock())
        kb.open()
        kb.toggle()
        assertEquals(Dock.None, dock())
    }

    @Test fun `返回键：键盘关着时不拦，交给外面（离开会话）`() {
        assertFalse(kb.back())
        chosen()
        assertTrue(kb.back())
        assertFalse(kb.back())
    }

    // ── ⌨ 切换 ──

    @Test fun `⌨：切到另一种并记住，键盘保持开着，「不再问」不变`() {
        chosen(TerminalKeyboard.Panel)
        kb.switchKind()
        assertTrue(kb.open)
        assertEquals(Dock.KeyBar, dock())
        assertEquals(TerminalKeyboard.System, prefs.kind)
        assertEquals(KeyboardAsk.Never, prefs.ask)
        kb.switchKind()
        assertEquals(Dock.Panel, dock())
        // 收起再打开：上次用的那一种
        kb.switchKind()
        kb.close()
        kb.open()
        assertEquals(Dock.KeyBar, dock())
    }

    // ── 持久化 ──

    @Test fun `重启应用：选的哪种、不再问都还在；键盘是关着的，打开直接是上次那种`() {
        chosen(TerminalKeyboard.System)
        val again = KeyboardToggle(prefs)
        assertEquals(KeyboardPhase.Closed, again.phase)
        again.open()
        assertEquals(KeyboardPhase.Open, again.phase)
        assertEquals(TerminalKeyboard.System, again.kind)
    }

    @Test fun `设置里重置「不再问」：下次打开再问一次，上次的类型还记着`() {
        chosen(TerminalKeyboard.System)
        kb.close()
        prefs.ask = KeyboardAsk.First
        kb.open()
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        assertTrue(kb.dontAsk)
        assertEquals(TerminalKeyboard.System, kb.kind)
    }

    @Test fun `在别处改了类型（设置页、路径输入框上的 ⌨）：开着的键盘跟着换`() {
        chosen(TerminalKeyboard.Panel)
        prefs.kind = TerminalKeyboard.System
        assertEquals(Dock.KeyBar, dock())
    }

    // ── 状态要稳 ──

    @Test fun `切会话：开关不属于哪一个会话，换了会话的输入对象 · 视图状态，开没开、哪一种都不变`() {
        chosen(TerminalKeyboard.Panel)
        val a = TerminalInput(controller)
        val b = TerminalInput(TerminalController(Sink()))
        a.keyboard.page = 2 // 面板翻到哪一页是会话自己的
        assertEquals(0, b.keyboard.page)
        assertEquals(Dock.Panel, dock())
        assertTrue(kb.open)
        kb.close()
        assertEquals(Dock.None, dock())
    }

    @Test fun `离开终端会话再进来：键盘是关着的，不弹选择条；重选到一半离开也一样`() {
        chosen()
        kb.reset()
        assertEquals(KeyboardPhase.Closed, kb.phase)
        kb.open()
        kb.rechoose()
        kb.reset()
        assertEquals(KeyboardPhase.Closed, kb.phase)
        // 之前「从开着的键盘上重选」留下的痕迹不带过来
        kb.rechoose()
        kb.cancel()
        assertEquals(KeyboardPhase.Closed, kb.phase)
    }

    @Test fun `内置键盘开着，别的输入框把系统键盘带出来：面板让位，它收起后面板回来（开关没变）`() {
        chosen(TerminalKeyboard.Panel)
        assertEquals(Dock.None, dock(ime = true))
        assertTrue(kb.open)
        assertEquals(Dock.Panel, dock(ime = false))
        // 面板模式下系统键盘的出没与开关无关
        assertFalse(kb.imeGone(visible = true, wanted = false))
        assertFalse(kb.imeGone(visible = false, wanted = false))
    }

    @Test fun `系统键盘：弹出来之后被返回键收起 = 关闭；还没弹出来的那一小段不算`() {
        chosen(TerminalKeyboard.System)
        assertFalse("刚打开，系统键盘还在路上", kb.imeGone(visible = false, wanted = true))
        assertFalse(kb.imeGone(visible = true, wanted = true))
        assertTrue("弹出来过、现在没了", kb.imeGone(visible = false, wanted = true))
        kb.close()
        assertEquals(Dock.None, dock())
        // 再打开：重新等它弹出来，不会因为上一次的记录立刻又关掉
        kb.open()
        assertFalse(kb.imeGone(visible = false, wanted = true))
    }

    @Test fun `转屏：系统键盘闪一下又回来，不关`() {
        chosen(TerminalKeyboard.System)
        kb.imeGone(visible = true, wanted = true)
        // 界面拿到 true 之后会等一小段再关；这段时间里它回来了，等待被取消
        assertTrue(kb.imeGone(visible = false, wanted = true))
        assertFalse(kb.imeGone(visible = true, wanted = true))
        assertTrue(kb.open)
        assertEquals(Dock.KeyBar, dock(ime = true))
    }

    @Test fun `打开文件抽屉 · 预览（它把系统键盘收走）再回来：键盘还开着，由界面重新弹`() {
        chosen(TerminalKeyboard.System)
        kb.imeGone(visible = true, wanted = true)
        // 抽屉盖上来：不再是终端的系统键盘在场
        assertFalse(kb.imeGone(visible = false, wanted = false))
        assertTrue(kb.open)
        assertTrue(KeyboardDock.softKeyboard(kb.phase, kb.kind))
        // 回来：还没重新弹出来的那一小段不算收起
        assertFalse(kb.imeGone(visible = false, wanted = true))
        assertFalse(kb.imeGone(visible = true, wanted = true))
        assertTrue(kb.open)
    }

    @Test fun `切到面板再切回系统键盘：重新等它弹出来`() {
        chosen(TerminalKeyboard.System)
        kb.imeGone(visible = true, wanted = true)
        kb.switchKind()
        kb.switchKind()
        assertFalse(kb.imeGone(visible = false, wanted = true))
    }

    // ── 单击 ──

    private class Sink : ShellSession {
        private val out = ByteArrayOutputStream()
        override val displayName = "t"
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        fun hex(): String = out.toByteArray().joinToString(" ") { "%02X".format(it) }.also { out.reset() }
    }

    private val session = Sink()
    private val controller by lazy {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TerminalController(session)
    }
    private val view = TerminalViewState()

    @After fun tearDown() = Dispatchers.resetMain()

    /** 在终端内容区点一下（第 3 列第 2 行），走的是视图里的同一段：判定 → 执行。 */
    private fun tap(afterLongPress: Boolean = false, moved: Boolean = false): TapAction {
        val action = TerminalTap.decide(afterLongPress, moved, view.selection != null, kb.phase, controller.mouse.reporting)
        TerminalTap.perform(action, view, controller, col = 2, row = 1, keyboard = kb::toggle)
        return action
    }

    @Test fun `单击打开键盘：不向会话写任何字节（第一次出选择条、选过之后直接打开，都一样）`() {
        controller.feedLocal("$ ")
        assertEquals(TapAction.Keyboard, tap())
        assertEquals(KeyboardPhase.Choosing, kb.phase)
        assertEquals("", session.hex())
        kb.pick(TerminalKeyboard.Panel, dontAsk = true)
        kb.close()
        assertEquals(TapAction.Keyboard, tap())
        assertTrue(kb.open)
        assertEquals("", session.hex())
    }

    @Test fun `单击收起键盘 · 关掉选择条：也不写字节`() {
        controller.feedLocal("$ ")
        chosen()
        assertEquals(TapAction.Keyboard, tap())
        assertEquals(KeyboardPhase.Closed, kb.phase)
        kb.rechoose()
        assertEquals(TapAction.Keyboard, tap())
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertEquals("", session.hex())
    }

    @Test fun `程序开了鼠标跟踪、键盘关着：单击只打开键盘，不发鼠标点击`() {
        controller.feedLocal("\u001b[?1000h\u001b[?1006h")
        chosen()
        kb.close()
        assertEquals(TapAction.Keyboard, tap())
        assertTrue(kb.open)
        assertEquals("", session.hex())
    }

    @Test fun `Windows ConPTY 只发 1003 和 1006：键盘开着单击也是鼠标点击，键盘关着只开键盘`() {
        controller.feedLocal(TuiFixtures.CONPTY)
        chosen()
        assertEquals(TapAction.Click, tap())
        assertEquals("1B 5B 3C 30 3B 33 3B 32 4D 1B 5B 3C 30 3B 33 3B 32 6D", session.hex())
        kb.close()
        assertEquals(TapAction.Keyboard, tap())
        assertEquals("", session.hex())
    }

    @Test fun `程序开了鼠标跟踪、键盘开着：单击照旧是鼠标点击（按下 + 松开），键盘不动`() {
        controller.feedLocal("\u001b[?1000h\u001b[?1006h")
        chosen()
        assertEquals(TapAction.Click, tap())
        assertTrue(kb.open)
        // SGR 编码：ESC [ < 0 ; 3 ; 2 M，然后同样的坐标以 m 结尾
        assertEquals("1B 5B 3C 30 3B 33 3B 32 4D 1B 5B 3C 30 3B 33 3B 32 6D", session.hex())
        // 选择条开着时点一下是关掉选择条，不是点击
        kb.rechoose()
        assertEquals(TapAction.Keyboard, tap())
        assertEquals("", session.hex())
    }

    @Test fun `有选区时单击：只退出选择态，键盘开着的不会被关掉、关着的不会被打开，不写字节`() {
        controller.feedLocal("hello world\r\n")
        chosen()
        view.selection = Selection(0, 0, 4, 0)
        assertEquals(TapAction.ClearSelection, tap())
        assertNull(view.selection)
        assertTrue("键盘还开着", kb.open)
        kb.close()
        view.selection = Selection(0, 0, 4, 0)
        assertEquals(TapAction.ClearSelection, tap())
        assertEquals(KeyboardPhase.Closed, kb.phase)
        // 鼠标跟踪开着也一样：先退出选择态
        controller.feedLocal("\u001b[?1000h")
        kb.open()
        view.selection = Selection(0, 0, 4, 0)
        assertEquals(TapAction.ClearSelection, tap())
        assertEquals("", session.hex())
    }

    @Test fun `手指落下后横着划开再抬手：不算单击——键盘不开不关、选区不清、鼠标跟踪开着也不发点击`() {
        controller.feedLocal("hello world\r\n")
        assertEquals(TapAction.None, tap(moved = true))
        assertEquals(KeyboardPhase.Closed, kb.phase)
        chosen()
        assertEquals(TapAction.None, tap(moved = true))
        assertTrue(kb.open)
        view.selection = Selection(0, 0, 4, 0)
        assertEquals(TapAction.None, tap(moved = true))
        assertEquals(Selection(0, 0, 4, 0), view.selection)
        view.selection = null
        controller.feedLocal("\u001b[?1000h")
        assertEquals(TapAction.None, tap(moved = true))
        assertEquals("", session.hex())
    }

    @Test fun `长按选词后原地抬手的那一下不算单击：选区留着，键盘不动，不写字节`() {
        controller.feedLocal("hello world\r\n")
        view.selection = Selection(0, 0, 4, 0)
        assertEquals(TapAction.None, tap(afterLongPress = true))
        assertEquals(Selection(0, 0, 4, 0), view.selection)
        assertEquals(KeyboardPhase.Closed, kb.phase)
        assertEquals("", session.hex())
    }
}
