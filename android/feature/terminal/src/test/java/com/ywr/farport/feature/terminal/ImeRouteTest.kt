package com.ywr.farport.feature.terminal

import android.view.KeyEvent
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * 两个会话标签共用一块终端界面时，输入法连接的去向（问题：停在第一个标签上打字 / 语音输入，字进了第二个标签）。
 * 这里只测路由本身：连接领到的会话、换会话后旧连接作废；节点上的重建连接见设备端的 TerminalImeSwitchTest。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ImeRouteTest {
    private class Sink(override val displayName: String) : ShellSession {
        private val out = ByteArrayOutputStream()
        override val state = MutableStateFlow<SessionState>(SessionState.Connected)
        override val latencyMs = MutableStateFlow<Int?>(null)
        override fun connect(columns: Int, rows: Int, output: ShellOutput) {}
        override fun write(data: ByteArray, offset: Int, length: Int) { out.write(data, offset, length) }
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
        fun take(): String = out.toString(Charsets.UTF_8).also { out.reset() }
    }

    private val macMini = Sink("mac-mini")
    private val shDev = Sink("sh-dev")
    private lateinit var a: TerminalInput
    private lateinit var b: TerminalInput

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        a = TerminalInput(TerminalController(macMini)) { 0L }
        b = TerminalInput(TerminalController(shDev)) { 0L }
    }

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun `连接领到的是建立时的会话`() {
        val route = ImeRoute(a)
        val lease = route.lease()
        assertSame(a, lease())
        TerminalImeSink(lease).commitText("ls")
        assertEquals("ls", macMini.take())
        assertEquals("", shDev.take())
    }

    @Test fun `同一个会话重组不算换，连接不用重建，旧连接照常可用`() {
        val route = ImeRoute(a)
        val lease = route.lease()
        assertFalse(route.retarget(a))
        assertSame(a, lease())
    }

    @Test fun `切到别的标签后，旧连接上的字、退格、回车都不再写进任何会话`() {
        val route = ImeRoute(b)
        val old = TerminalImeSink(route.lease())
        assertTrue(route.retarget(a))
        old.commitText("看一下当前设备上的")
        old.sendKey(KeyEvent.KEYCODE_DEL)
        old.onEditorAction()
        assertEquals("", macMini.take())
        assertEquals("", shDev.take())
    }

    @Test fun `过期连接上的按键吃掉，不交回 View 再分发一次`() {
        val route = ImeRoute(b)
        val old = TerminalImeSink(route.lease())
        route.retarget(a)
        assertTrue(old.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertEquals("", macMini.take() + shDev.take())
    }

    @Test fun `切过去以后新建的连接写进当前标签`() {
        val route = ImeRoute(b)
        route.retarget(a)
        val now = TerminalImeSink(route.lease())
        now.commitText("echo hi")
        now.onEditorAction()
        assertEquals("echo hi\r", macMini.take())
        assertEquals("", shDev.take())
    }

    @Test fun `来回切：每次只有最新的连接有效`() {
        val route = ImeRoute(a)
        val first = route.lease()
        route.retarget(b)
        val second = route.lease()
        route.retarget(a)
        val third = route.lease()
        assertNull(first())
        assertNull(second())
        assertSame(a, third())
        assertSame(a, route.target)
    }
}
